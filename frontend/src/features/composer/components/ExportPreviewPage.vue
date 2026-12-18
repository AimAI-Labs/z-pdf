<script setup lang="ts">
import { ref, useTemplateRef, watch } from "vue";
import { loadPdfModule, releaseCanvas, renderPageToCanvas, type RenderTask } from "@/lib/pdfjs";
import { usePdfDocument } from "../../workbench/preview/usePdfDocument";
import type { ComposedPdf } from "../composerApi";

const props = defineProps<{ pdf: ComposedPdf; page: number; zoom: number }>();
const stage = useTemplateRef<HTMLElement>("stage");
const size = ref({ width: 0, height: 0 });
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
  observer.observe(element);
  cleanup(() => observer.disconnect());
});

watch(
  [pdfDocument, () => props.page, () => props.zoom, size],
  async ([doc, number, zoom, bounds], _, cleanup) => {
    const target = stage.value;
    if (!target || !doc || !bounds.width || !bounds.height) return;
    loading.value = true;
    renderError.value = "";
    let cancelled = false;
    let render: RenderTask | undefined;
    const canvas = document.createElement("canvas");
    cleanup(() => {
      cancelled = true;
      render?.cancel();
      canvas.remove();
      releaseCanvas(canvas);
    });
    try {
      const module = await loadPdfModule();
      if (cancelled) return;
      const page = await doc.getPage(number);
      if (cancelled) return;
      const initial = page.getViewport({ scale: 1 });
      const scale = Math.min(bounds.width / initial.width, bounds.height / initial.height) * zoom;
      const viewport = page.getViewport({ scale });
      const pixelRatio = Math.min(
        window.devicePixelRatio || 1,
        Math.sqrt(6_000_000 / (viewport.width * viewport.height)),
        8192 / Math.max(viewport.width, viewport.height),
      );
      render = renderPageToCanvas(module, page, { canvas, viewport, pixelRatio });
      await render.promise;
      if (cancelled) return;
      canvas.className = "m-auto max-w-none shrink-0 bg-white shadow-lg";
      canvas.setAttribute("aria-label", `PDF 第 ${number} 页`);
      target.append(canvas);
      page.cleanup();
    } catch {
      if (!cancelled) renderError.value = "此页无法预览，可下载 PDF 查看。";
    } finally {
      if (!cancelled) loading.value = false;
    }
  },
);
</script>

<template>
  <div class="relative min-h-0 flex-1 bg-muted">
    <div
      ref="stage"
      class="absolute inset-0 flex overflow-auto overscroll-contain p-4 [scrollbar-gutter:stable_both-edges]"
    />
    <p
      v-if="loadError || renderError || loading"
      class="absolute inset-0 grid place-items-center text-sm text-muted-foreground"
      role="status"
    >
      {{ loadError || renderError || "正在渲染…" }}
    </p>
  </div>
</template>
