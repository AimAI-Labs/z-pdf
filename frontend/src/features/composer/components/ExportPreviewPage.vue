<script setup lang="ts">
import { computed, ref, shallowRef, useTemplateRef, watch } from "vue";
import {
  loadPdfModule,
  releaseCanvas,
  renderPageToCanvas,
  type PdfPage,
  type RenderTask,
} from "@/lib/pdfjs";
import { usePdfDocument } from "../../workbench/preview/usePdfDocument";
import type { ComposedPdf } from "../composerApi";
import { useCanvasWheelZoom } from "../composables/useCanvasWheelZoom";

const props = defineProps<{ pdf: ComposedPdf; page: number }>();
const zoom = defineModel<number>("zoom", { required: true });
const stage = useTemplateRef<HTMLElement>("stage");
const sheet = useTemplateRef<HTMLElement>("sheet");
const handleWheel = useCanvasWheelZoom(stage, sheet, zoom, (next) => (zoom.value = next));
const size = ref({ width: 0, height: 0 });
const page = shallowRef<PdfPage>();
const loading = ref(true);
const renderError = ref("");
const { pdfDocument, loadError } = usePdfDocument({
  bytes: ref(props.pdf.bytes),
  snapshotKey: ref(props.pdf.sha256),
  onLoaded: () => {},
});

watch(stage, (element, _, cleanup) => {
  if (!element) return;
  const observer = new ResizeObserver(([entry]) => {
    if (entry) size.value = entry.contentRect;
  });
  observer.observe(element, { box: "border-box" });
  cleanup(() => observer.disconnect());
});

let displayed: HTMLCanvasElement | undefined;
watch([pdfDocument, () => props.page], async ([doc, number], _, cleanup) => {
  if (!doc) return;
  stage.value?.scrollTo(0, 0);
  loading.value = true;
  renderError.value = "";
  let cancelled = false;
  cleanup(() => {
    cancelled = true;
    page.value?.cleanup();
    page.value = undefined;
    if (displayed) {
      displayed.remove();
      releaseCanvas(displayed);
      displayed = undefined;
    }
  });
  try {
    const loaded = await doc.getPage(number);
    if (!cancelled) page.value = loaded;
  } catch {
    if (!cancelled) renderError.value = "此页无法预览，可下载 PDF 查看。";
  }
});

// Resize the sheet synchronously so wheel anchoring never waits for PDF.js.
const viewport = computed(() => {
  const { width, height } = size.value;
  if (!page.value || !width || !height) return;
  const initial = page.value.getViewport({ scale: 1 });
  const fit = Math.min(width / initial.width, height / initial.height);
  return page.value.getViewport({ scale: fit * zoom.value });
});

watch(viewport, async (view, _, cleanup) => {
  const target = sheet.value;
  const current = page.value;
  if (!target || !current || !view) return;
  renderError.value = "";
  let cancelled = false;
  let render: RenderTask | undefined;
  const canvas = document.createElement("canvas");
  cleanup(() => {
    cancelled = true;
    render?.cancel();
  });
  try {
    const module = await loadPdfModule();
    if (cancelled) return;
    const pixelRatio = Math.min(
      window.devicePixelRatio || 1,
      Math.sqrt(6_000_000 / (view.width * view.height)),
      8192 / Math.max(view.width, view.height),
    );
    render = renderPageToCanvas(module, current, {
      canvas,
      viewport: view,
      pixelRatio,
      styleSize: false,
    });
    await render.promise;
    if (cancelled) return;
    canvas.className = "size-full max-w-none";
    canvas.setAttribute("aria-label", `PDF 第 ${props.page} 页`);
    target.replaceChildren(canvas);
    if (displayed) releaseCanvas(displayed);
    displayed = canvas;
  } catch {
    if (!cancelled) renderError.value = "此页无法预览，可下载 PDF 查看。";
  } finally {
    if (canvas !== displayed) releaseCanvas(canvas);
    if (!cancelled) loading.value = false;
  }
});
</script>

<template>
  <div class="relative min-h-0 flex-1 bg-muted">
    <div
      ref="stage"
      class="absolute inset-0 flex overflow-auto overscroll-contain p-4 [overflow-anchor:none] [scrollbar-gutter:stable_both-edges]"
      @wheel="handleWheel"
    >
      <div
        ref="sheet"
        class="m-auto shrink-0 bg-white shadow-lg"
        :style="viewport && { width: viewport.width + 'px', height: viewport.height + 'px' }"
      />
    </div>
    <p
      v-if="loadError || renderError || loading"
      class="pointer-events-none absolute inset-0 grid place-items-center text-sm text-muted-foreground"
      role="status"
    >
      {{ loadError || renderError || "正在渲染…" }}
    </p>
  </div>
</template>
