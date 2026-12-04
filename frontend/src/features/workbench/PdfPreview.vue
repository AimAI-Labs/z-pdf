<script setup lang="ts">
import { computed, ref, shallowRef, useTemplateRef, watch } from "vue";
import {
  loadDocument,
  loadPdfModule,
  type LoadingTask,
  type PdfDocument,
  type Viewport,
} from "./pdfjs";

interface Marker {
  name: string;
  rect: readonly number[];
}

const props = defineProps<{
  source: string;
  pageNumber: number;
  pageCount: number;
  markers: readonly Marker[];
  activeField: string | null;
}>();
const emit = defineEmits<{ page: [number]; field: [string] }>();

const scrollArea = useTemplateRef<HTMLElement>("scrollArea");
const paper = useTemplateRef<HTMLElement>("paper");
const showPage = ref(false);
const width = ref(0);
const zoom = ref(1);
const pdfDocument = shallowRef<PdfDocument>();
const viewport = shallowRef<Viewport>();
const loadError = ref("");
const renderError = ref("");
let destroying = Promise.resolve();

watch(
  scrollArea,
  (element, _, onCleanup) => {
    if (!element) return;
    const resize = new ResizeObserver(([entry]) => {
      width.value = entry?.contentRect.width ?? 0;
    });
    resize.observe(element);
    const visibility = new IntersectionObserver(([entry]) => {
      showPage.value = entry?.isIntersecting ?? false;
    });
    visibility.observe(element);
    onCleanup(() => {
      resize.disconnect();
      visibility.disconnect();
    });
  },
  { flush: "post" },
);

watch(
  () => props.source,
  (source, _, onCleanup) => {
    pdfDocument.value = undefined;
    loadError.value = "";
    let cancelled = false;
    let task: LoadingTask | undefined;
    onCleanup(() => {
      cancelled = true;
      if (task) destroying = task.destroy().catch(() => undefined);
    });

    void (async () => {
      try {
        await destroying;
        const pdf = await loadPdfModule();
        if (cancelled) return;
        task = loadDocument(pdf, source);
        const loaded = await task.promise;
        if (!cancelled) pdfDocument.value = loaded;
      } catch {
        if (!cancelled) loadError.value = "PDF 加载失败。请检查文档权限或同源预览资源。";
      }
    })();
  },
  { immediate: true },
);

watch(
  [pdfDocument, () => props.pageNumber, zoom, width, paper, showPage],
  ([document, pageNumber, magnification, availableWidth, target, visible], _, onCleanup) => {
    renderError.value = "";
    viewport.value = undefined;
    if (!document || !target || !visible || availableWidth <= 0) return;
    if (pageNumber < 1 || pageNumber > document.numPages) return;

    let cancelled = false;
    let cancelRender: (() => void) | undefined;
    let cancelText: (() => void) | undefined;
    const canvas = window.document.createElement("canvas");
    const text = window.document.createElement("div");
    canvas.setAttribute("aria-hidden", "true");
    text.className = "pdf-text";
    target.replaceChildren(canvas, text);
    onCleanup(() => {
      cancelled = true;
      cancelText?.();
      cancelRender?.();
      canvas.remove();
      text.remove();
    });

    void (async () => {
      let page: Awaited<ReturnType<PdfDocument["getPage"]>> | undefined;
      try {
        const pdf = await loadPdfModule();
        if (cancelled) return;
        page = await document.getPage(pageNumber);
        if (cancelled) return;
        const initial = page.getViewport({ scale: 1 });
        const maxDimension = Math.max(initial.width, initial.height);
        const scale = Math.min(1.5, availableWidth / initial.width) * magnification;
        const view = page.getViewport({ scale: Math.min(scale, 6400 / maxDimension) });
        if (
          !Number.isFinite(view.width) ||
          !Number.isFinite(view.height) ||
          view.width < 1 ||
          view.height < 1
        ) {
          throw new Error("Invalid page size");
        }

        const ratio = Math.min(
          window.devicePixelRatio || 1,
          3,
          Math.sqrt(6_000_000 / (view.width * view.height)),
          8192 / Math.max(view.width, view.height),
        );
        canvas.width = Math.max(1, Math.floor(view.width * ratio));
        canvas.height = Math.max(1, Math.floor(view.height * ratio));
        canvas.style.width = `${view.width}px`;
        canvas.style.height = `${view.height}px`;
        text.style.setProperty("--total-scale-factor", String(view.scale * view.userUnit));
        text.style.setProperty("--scale-round-x", "1px");
        text.style.setProperty("--scale-round-y", "1px");
        viewport.value = view;

        const render = page.render({
          canvas,
          viewport: view,
          annotationMode: pdf.AnnotationMode.ENABLE,
          transform: [canvas.width / view.width, 0, 0, canvas.height / view.height, 0, 0],
        });
        cancelRender = () => render.cancel();
        await render.promise;
        cancelRender = undefined;
        if (cancelled) return;

        const layer = new pdf.TextLayer({
          container: text,
          viewport: view,
          textContentSource: page.streamTextContent(),
        });
        cancelText = () => layer.cancel();
        await layer.render().catch(() => {
          text.replaceChildren();
        });
        cancelText = undefined;
      } catch {
        if (!cancelled) renderError.value = "此页无法预览。";
      } finally {
        if (cancelled || renderError.value) {
          canvas.width = 0;
          canvas.height = 0;
        }
        page?.cleanup();
      }
    })();
  },
  { flush: "post" },
);

const overlays = computed(() => {
  const view = viewport.value;
  if (!view) return [];
  return props.markers.map((marker, index) => {
    const [x1 = 0, y1 = 0, x2 = 0, y2 = 0] = view.convertToViewportRectangle(marker.rect);
    return {
      ...marker,
      key: index,
      style: {
        left: `${Math.min(x1, x2)}px`,
        top: `${Math.min(y1, y2)}px`,
        width: `${Math.abs(x2 - x1)}px`,
        height: `${Math.abs(y2 - y1)}px`,
      },
    };
  });
});

function selectMarker(marker: Marker, event: MouseEvent) {
  const view = viewport.value;
  const target = paper.value;
  if (event.detail > 0 && view && target) {
    const bounds = target.getBoundingClientRect();
    const [x = NaN, y = NaN] = view.convertToPdfPoint(
      event.clientX - bounds.left,
      event.clientY - bounds.top,
    );
    const [xmin = 0, ymin = 0, xmax = 0, ymax = 0] = marker.rect;
    if (x < xmin || x > xmax || y < ymin || y > ymax) return;
  }
  emit("field", marker.name);
}
</script>

<template>
  <section class="preview" aria-label="PDF 预览">
    <div class="preview-toolbar">
      <div class="pagination">
        <button type="button" :disabled="pageNumber <= 1" @click="emit('page', pageNumber - 1)">
          上一页
        </button>
        <label class="page-number">
          <span class="sr-only">页码</span>
          <input
            type="number"
            min="1"
            :max="pageCount"
            :value="pageNumber"
            @change="
              (event) => {
                const input = event.target as HTMLInputElement;
                const value = input.valueAsNumber;
                if (Number.isInteger(value) && value >= 1 && value <= pageCount)
                  emit('page', value);
                else input.value = String(pageNumber);
              }
            "
          />
          <span aria-hidden="true">/ {{ pageCount }}</span>
        </label>
        <button
          type="button"
          :disabled="pageNumber >= pageCount"
          @click="emit('page', pageNumber + 1)"
        >
          下一页
        </button>
      </div>
      <label class="magnification"
        >缩放
        <select v-model.number="zoom">
          <option :value="0.75">75%</option>
          <option :value="1">适合宽度</option>
          <option :value="1.25">125%</option>
          <option :value="1.5">150%</option>
          <option :value="2">200%</option>
        </select>
      </label>
    </div>
    <div ref="scrollArea" class="preview-area" tabindex="0" aria-label="可滚动的 PDF 页面">
      <p v-if="loadError || renderError" class="preview-message" role="status">
        {{ loadError || renderError }}
      </p>
      <p v-else-if="!viewport" class="preview-message" role="status">正在加载 PDF…</p>
      <div
        class="preview-page"
        :style="viewport ? { width: viewport.width + 'px', height: viewport.height + 'px' } : {}"
      >
        <div ref="paper" class="preview-paper"></div>
        <div v-if="!renderError" class="marker-layer">
          <button
            v-for="marker in overlays"
            :key="marker.key"
            type="button"
            :aria-label="`定位字段 ${marker.name}`"
            :class="{ selected: marker.name === activeField }"
            :style="marker.style"
            @click="selectMarker(marker, $event)"
          ></button>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.preview {
  min-width: 0;
}
.preview-toolbar,
.pagination,
.page-number,
.magnification {
  display: flex;
  align-items: center;
  gap: 0.45rem;
}
.preview-toolbar {
  justify-content: space-between;
  flex-wrap: wrap;
  padding: 0.65rem;
  border-bottom: 1px solid var(--border);
  background: var(--surface);
}
.page-number input {
  width: 4rem;
}
.preview-area {
  min-height: 22rem;
  height: min(68vh, 54rem);
  overflow: auto;
  background: var(--surface-subtle);
  padding: 12px;
}
.preview-message {
  margin: 0.25rem;
}
.preview-page {
  position: relative;
  margin-inline: auto;
  background: white;
}
.preview-paper,
.marker-layer {
  position: absolute;
  inset: 0;
  overflow: hidden;
}
.preview-paper :deep(canvas) {
  display: block;
}
.preview-paper :deep(.pdf-text) {
  position: absolute;
  inset: 0;
  overflow: clip;
  line-height: 1;
  text-size-adjust: none;
  transform-origin: 0 0;
  --min-font-size: 1;
}
.preview-paper :deep(.pdf-text[data-main-rotation="90"]) {
  transform: rotate(90deg) translateY(-100%);
}
.preview-paper :deep(.pdf-text[data-main-rotation="180"]) {
  transform: rotate(180deg) translate(-100%, -100%);
}
.preview-paper :deep(.pdf-text[data-main-rotation="270"]) {
  transform: rotate(270deg) translateX(-100%);
}
.preview-paper :deep(.pdf-text span),
.preview-paper :deep(.pdf-text br) {
  position: absolute;
  white-space: pre;
  transform-origin: 0 0;
  color: transparent;
}
.preview-paper :deep(.pdf-text span:not(.markedContent)) {
  font-size: calc(var(--total-scale-factor) * var(--min-font-size) * var(--font-height, 0));
  transform: rotate(var(--rotate, 0deg)) scaleX(var(--scale-x, 1))
    scale(calc(1 / var(--min-font-size)));
}
.preview-paper :deep(.markedContent) {
  display: contents;
}
.preview-paper :deep(.pdf-text ::selection) {
  background: rgb(37 99 235 / 32%);
  color: transparent;
}
.marker-layer {
  pointer-events: none;
}
.marker-layer button {
  position: absolute;
  padding: 0;
  pointer-events: auto;
  border: 1px solid rgb(29 78 216 / 50%);
  border-radius: 0;
  background: transparent;
}
.marker-layer button:hover,
.marker-layer button.selected,
.marker-layer button:focus-visible {
  border-color: var(--accent);
  background: rgb(37 99 235 / 14%);
}
</style>
