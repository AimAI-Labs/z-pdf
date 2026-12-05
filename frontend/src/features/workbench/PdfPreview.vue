<script setup lang="ts">
import { ChevronLeft, ChevronRight, Crosshair, X } from "@lucide/vue";
import { computed, nextTick, ref, shallowRef, useTemplateRef, watch } from "vue";
import { Button } from "@/components/ui/button";
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from "@/components/ui/collapsible";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import type { SignaturePlacement, StreamHighlight } from "./api";
import {
  loadDocument,
  loadPdfModule,
  type LoadingTask,
  type PdfDocument,
  type Viewport,
} from "./pdfjs";
import {
  WHEEL_ZOOM_THRESHOLD,
  clampZoom,
  formatZoomLabel,
  normalizeWheelDeltaY,
  stepZoom,
} from "./previewZoom";

interface Marker {
  name: string;
  rect: readonly number[];
}

const props = defineProps<{
  bytes: Uint8Array;
  snapshotKey: string;
  pageNumber: number;
  pageCount?: number;
  markers?: readonly Marker[];
  activeField?: string | null;
  placement?: SignaturePlacement;
  placementEnabled?: boolean;
  streamHighlight?: StreamHighlight;
}>();
const emit = defineEmits<{
  page: [number];
  field: [string];
  placement: [SignaturePlacement | undefined];
  loaded: [number];
}>();

const scrollArea = useTemplateRef<HTMLElement>("scrollArea");
const paper = useTemplateRef<HTMLElement>("paper");
const placementToggle = ref<HTMLButtonElement | null>(null);
const coordinateForm = useTemplateRef<HTMLFormElement>("coordinateForm");
const coordinateOpen = ref(false);
const showPage = ref(false);
const width = ref(0);
const zoom = ref(1);
const pdfDocument = shallowRef<PdfDocument>();
const viewport = shallowRef<Viewport>();
const pageReady = ref(false);
const loadError = ref("");
const renderError = ref("");
const picking = ref(false);
const firstCorner = shallowRef<readonly [number, number]>();
const coordinateLabels = ["左边界 X", "下边界 Y", "右边界 X", "上边界 Y"];
let destroying = Promise.resolve();

watch([() => props.pageNumber, () => props.placementEnabled], () => {
  stopPicking();
  coordinateOpen.value = false;
});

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
    let wheelDelta = 0;
    const handleWheel = (event: WheelEvent) => {
      if (!event.ctrlKey && !event.metaKey) return;
      event.preventDefault();
      if (event.deltaY === 0) return;
      const delta = normalizeWheelDeltaY(event.deltaY, event.deltaMode);
      if (wheelDelta !== 0 && Math.sign(wheelDelta) !== Math.sign(delta)) {
        wheelDelta = 0;
      }
      wheelDelta += delta;
      if (Math.abs(wheelDelta) < WHEEL_ZOOM_THRESHOLD) return;
      const direction = wheelDelta < 0 ? 1 : -1;
      wheelDelta = 0;
      zoom.value = stepZoom(zoom.value, direction);
    };
    element.addEventListener("wheel", handleWheel, { passive: false });
    onCleanup(() => {
      resize.disconnect();
      visibility.disconnect();
      element.removeEventListener("wheel", handleWheel);
    });
  },
  { flush: "post" },
);

watch(
  () => props.snapshotKey,
  (_, __, onCleanup) => {
    pdfDocument.value = undefined;
    loadError.value = "";
    const bytes = props.bytes;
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
        task = loadDocument(pdf, bytes);
        const loaded = await task.promise;
        if (!cancelled) {
          pdfDocument.value = loaded;
          emit("loaded", loaded.numPages);
        }
      } catch (error) {
        if (!cancelled) {
          if (import.meta.env.DEV) console.error("[PdfPreview] load failed", error);
          loadError.value = "PDF 加载失败。请检查文件完整性或同源预览资源。";
        }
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
    pageReady.value = false;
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
      if (!cancelRender) releaseCanvas(canvas);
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
        pageReady.value = true;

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
      } catch (error) {
        if (!cancelled) {
          if (import.meta.env.DEV) console.error("[PdfPreview] render failed", error);
          pageReady.value = false;
          renderError.value = "此页无法预览。";
        }
      } finally {
        if (cancelled || renderError.value) releaseCanvas(canvas);
        page?.cleanup();
      }
    })();
  },
  { flush: "post" },
);

function releaseCanvas(canvas: HTMLCanvasElement) {
  canvas.width = 0;
  canvas.height = 0;
}

const resolvedPageCount = computed(() => pdfDocument.value?.numPages ?? props.pageCount ?? 0);

const overlays = computed(() => {
  const view = viewport.value;
  if (!view) return [];
  return (props.markers ?? []).map((marker, index) => ({
    ...marker,
    key: index,
    style: rectangleStyle(view, marker.rect),
  }));
});

const pagePlacement = computed(() =>
  props.placement?.pageIndex === props.pageNumber - 1 ? props.placement : undefined,
);
const stamp = computed(() =>
  viewport.value && pagePlacement.value
    ? rectangleStyle(viewport.value, pagePlacement.value.rect)
    : undefined,
);
const pickedCorner = computed(() => {
  const view = viewport.value;
  const corner = firstCorner.value;
  return view && corner ? rectangleStyle(view, [...corner, ...corner]) : undefined;
});
const streamBox = computed(() => {
  const view = viewport.value;
  const highlight = props.streamHighlight;
  if (!view || !highlight || highlight.pageNumber !== props.pageNumber) return undefined;
  return {
    kind: highlight.kind,
    style: rectangleStyle(view, highlight.rect, 2),
  };
});

function rectangleStyle(view: Viewport, rect: readonly number[], minSize = 0) {
  const [x1 = 0, y1 = 0, x2 = 0, y2 = 0] = rect;
  const [left = 0, top = 0] = view.convertToViewportPoint(x1, y1);
  const [right = 0, bottom = 0] = view.convertToViewportPoint(x2, y2);
  return {
    left: `${Math.min(left, right)}px`,
    top: `${Math.min(top, bottom)}px`,
    width: `${Math.max(minSize, Math.abs(right - left))}px`,
    height: `${Math.max(minSize, Math.abs(bottom - top))}px`,
  };
}

function stopPicking() {
  picking.value = false;
  firstCorner.value = undefined;
}

function togglePicking() {
  if (picking.value) stopPicking();
  else picking.value = true;
}

function acceptPlacement(view: Viewport, x1: number, y1: number, x2: number, y2: number) {
  const [minX, minY, maxX, maxY] = view.viewBox;
  const left = Math.min(x1, x2);
  const bottom = Math.min(y1, y2);
  const right = Math.max(x1, x2);
  const top = Math.max(y1, y2);
  if (
    ![left, bottom, right, top].every(Number.isFinite) ||
    left < minX ||
    bottom < minY ||
    right > maxX ||
    top > maxY ||
    left >= right ||
    bottom >= top
  ) {
    toast.error("请选择当前页内两个不同的对角点。");
    return false;
  }
  emit("placement", {
    pageIndex: props.pageNumber - 1,
    rect: [left, bottom, right, top],
  });
  stopPicking();
  return true;
}

function selectCorner(event: MouseEvent) {
  const view = viewport.value;
  const bounds = paper.value?.getBoundingClientRect();
  if (!view || !bounds || !bounds.width || !bounds.height || !pageReady.value) return;
  if (event.detail === 0) {
    coordinateOpen.value = true;
    void nextTick(() => {
      coordinateForm.value?.querySelector("input")?.focus();
    });
    return;
  }

  const [x, y] = view.convertToPdfPoint(
    ((event.clientX - bounds.left) * view.width) / bounds.width,
    ((event.clientY - bounds.top) * view.height) / bounds.height,
  );
  if (x === undefined || y === undefined || !Number.isFinite(x) || !Number.isFinite(y)) return;
  const [minX, minY, maxX, maxY] = view.viewBox;
  const clampedX = Math.min(maxX, Math.max(minX, x));
  const clampedY = Math.min(maxY, Math.max(minY, y));
  const corner = firstCorner.value;
  if (!corner) firstCorner.value = [clampedX, clampedY];
  else if (acceptPlacement(view, ...corner, clampedX, clampedY)) placementToggle.value?.focus();
}

function enterCoordinates(event: SubmitEvent) {
  const view = viewport.value;
  if (!view || !pageReady.value || !(event.currentTarget instanceof HTMLFormElement)) return;
  const fields = new FormData(event.currentTarget);
  const coordinate = (index: number) => {
    const value = fields.get(String(index));
    return typeof value === "string" && value !== "" ? Number(value) : NaN;
  };
  acceptPlacement(view, coordinate(0), coordinate(1), coordinate(2), coordinate(3));
}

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

function updateZoom(value: unknown) {
  const parsed = Number(value);
  if (Number.isFinite(parsed) && parsed > 0) zoom.value = clampZoom(parsed);
}
</script>

<template>
  <section class="min-w-0" aria-label="PDF 预览">
    <div
      class="flex flex-wrap items-center justify-between gap-2 border-b border-border bg-card px-3 py-2.5"
    >
      <div class="flex items-center gap-1.5">
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="pageNumber <= 1 || resolvedPageCount <= 0"
          @click="emit('page', pageNumber - 1)"
        >
          <ChevronLeft class="size-3.5" />
          上一页
        </Button>
        <label class="flex items-center gap-1.5 text-sm text-muted-foreground">
          <span class="sr-only">页码</span>
          <input
            type="number"
            min="1"
            :max="Math.max(1, resolvedPageCount)"
            :value="pageNumber"
            :disabled="resolvedPageCount <= 0"
            class="h-7.5 w-14 rounded-md border border-input bg-card px-2 text-center text-sm text-foreground shadow-2xs transition-[border-color,box-shadow] duration-150 focus:outline-none focus:ring-2 focus:ring-ring/60 disabled:opacity-50"
            @change="
              (event) => {
                const input = event.target as HTMLInputElement;
                const value = input.valueAsNumber;
                if (Number.isInteger(value) && value >= 1 && value <= resolvedPageCount)
                  emit('page', value);
                else input.value = String(pageNumber);
              }
            "
          />
          <span aria-hidden="true">/ {{ resolvedPageCount > 0 ? resolvedPageCount : "—" }}</span>
        </label>
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="resolvedPageCount <= 0 || pageNumber >= resolvedPageCount"
          @click="emit('page', pageNumber + 1)"
        >
          下一页
          <ChevronRight class="size-3.5" />
        </Button>
      </div>

      <div class="flex items-center gap-2">
        <span class="text-xs font-medium text-muted-foreground">缩放</span>
        <Select :model-value="String(zoom)" @update:model-value="updateZoom">
          <SelectTrigger class="h-7.5 w-28 text-xs" aria-label="缩放比例">
            <SelectValue>{{ formatZoomLabel(zoom) }}</SelectValue>
          </SelectTrigger>
          <SelectContent>
            <SelectItem value="0.75">75%</SelectItem>
            <SelectItem value="1">适合宽度</SelectItem>
            <SelectItem value="1.25">125%</SelectItem>
            <SelectItem value="1.5">150%</SelectItem>
            <SelectItem value="2">200%</SelectItem>
          </SelectContent>
        </Select>
      </div>
    </div>

    <div v-if="placementEnabled" class="grid gap-2 border-b border-border bg-muted/30 px-3 py-2.5">
      <div class="flex flex-wrap items-center gap-2">
        <button
          ref="placementToggle"
          type="button"
          :aria-pressed="picking"
          :disabled="!pageReady"
          class="inline-flex h-7.5 items-center gap-1.5 rounded-md border px-2.5 text-xs font-medium transition-[color,background-color,border-color,box-shadow] duration-150 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring/60 disabled:pointer-events-none disabled:opacity-50"
          :class="
            picking
              ? 'border-primary bg-primary text-primary-foreground shadow-xs'
              : 'border-input bg-card text-foreground shadow-2xs hover:bg-accent'
          "
          @click="togglePicking"
        >
          <Crosshair class="size-3.5" />
          在预览中选择章位
        </button>
        <Button
          v-if="placement"
          type="button"
          variant="ghost"
          size="sm"
          @click="
            stopPicking();
            emit('placement', undefined);
          "
        >
          <X class="size-3.5" />
          清除章位
        </Button>
        <span v-if="placement" class="text-xs font-medium text-muted-foreground" role="status">
          章位在第 {{ placement.pageIndex + 1 }} 页
        </span>
      </div>

      <p v-if="picking" class="text-xs text-primary" role="status">
        {{ firstCorner ? "请选择矩形的另一个角。" : "请在当前页选择矩形的第一个角。" }}
      </p>

      <Collapsible v-if="viewport" :key="pageNumber" v-model:open="coordinateOpen">
        <CollapsibleTrigger as-child>
          <button
            type="button"
            class="group inline-flex items-center gap-1 text-xs font-medium text-muted-foreground transition-colors duration-150 hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring/60 rounded"
          >
            <ChevronRight
              class="size-3.5 transition-transform duration-200 group-data-[state=open]:rotate-90 motion-reduce:transition-none"
            />
            输入当前页的 PDF 坐标
          </button>
        </CollapsibleTrigger>
        <CollapsibleContent>
          <form
            ref="coordinateForm"
            class="mt-2 flex flex-wrap items-end gap-2 pt-0.5"
            @submit.prevent="enterCoordinates"
          >
            <label
              v-for="(label, index) in coordinateLabels"
              :key="label"
              class="grid gap-1 text-xs text-muted-foreground"
            >
              {{ label }}
              <input
                :name="String(index)"
                type="number"
                step="any"
                required
                :value="pagePlacement?.rect[index]"
                class="h-7.5 w-24 rounded-md border border-input bg-card px-2 text-xs text-foreground shadow-2xs transition-[border-color,box-shadow] duration-150 focus:outline-none focus:ring-2 focus:ring-ring/60"
              />
            </label>
            <Button type="submit" size="sm" variant="secondary" :disabled="!pageReady">
              应用章位
            </Button>
          </form>
        </CollapsibleContent>
      </Collapsible>
    </div>

    <div
      ref="scrollArea"
      class="preview-area bg-muted/60 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-ring/60"
      tabindex="0"
      aria-label="可滚动的 PDF 页面"
    >
      <p v-if="loadError || renderError" class="m-1 text-sm text-muted-foreground" role="status">
        {{ loadError || renderError }}
      </p>
      <p v-else-if="!viewport" class="m-1 text-sm text-muted-foreground" role="status">
        正在加载 PDF…
      </p>
      <!-- PDF 图层与章位坐标遵循红线：禁止任何位移动画或缩放过渡 -->
      <div
        class="preview-page shadow-sm ring-1 ring-slate-950/8"
        :style="viewport ? { width: viewport.width + 'px', height: viewport.height + 'px' } : {}"
      >
        <div ref="paper" class="preview-paper"></div>
        <div v-if="!renderError && !picking" class="marker-layer">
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
        <template v-if="pageReady && !renderError">
          <span
            v-if="streamBox"
            class="stream-highlight"
            :class="streamBox.kind === 'IMAGE' ? 'stream-highlight-image' : 'stream-highlight-text'"
            :style="streamBox.style"
            aria-hidden="true"
          ></span>
          <span v-if="stamp" class="signature-placement" :style="stamp" aria-hidden="true"></span>
          <span
            v-if="pickedCorner"
            class="placement-corner"
            :style="pickedCorner"
            aria-hidden="true"
          ></span>
          <button
            v-if="picking"
            type="button"
            class="placement-surface"
            tabindex="-1"
            aria-label="选取章位角点"
            @click="selectCorner"
            @keydown.esc.stop.prevent="
              stopPicking();
              placementToggle?.focus();
            "
          ></button>
        </template>
      </div>
    </div>
  </section>
</template>

<style scoped>
.preview-area {
  min-height: 22rem;
  height: min(68vh, 54rem);
  overflow: auto;
  padding: 14px;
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
  border: 1px solid rgb(29 78 216 / 45%);
  border-radius: 0;
  background: transparent;
  transition:
    background-color 120ms ease-out,
    border-color 120ms ease-out;
}
.marker-layer button:hover,
.marker-layer button.selected,
.marker-layer button:focus-visible {
  border-color: var(--primary);
  background: rgb(37 99 235 / 15%);
}
.signature-placement,
.stream-highlight,
.placement-corner,
.placement-surface {
  position: absolute;
}
.signature-placement,
.stream-highlight,
.placement-corner {
  pointer-events: none;
}
.stream-highlight-text {
  border: 2px solid #d97706;
  background: rgb(245 158 11 / 20%);
}
.stream-highlight-image {
  border: 2px solid #0891b2;
  background: rgb(6 182 212 / 16%);
}
.signature-placement {
  border: 2px solid #a32222;
  background: rgb(163 34 34 / 14%);
}
.placement-corner::after {
  position: absolute;
  content: "";
  width: 0.5rem;
  height: 0.5rem;
  border-radius: 50%;
  background: #a32222;
  transform: translate(-50%, -50%);
}
.placement-surface {
  inset: 0;
  width: 100%;
  padding: 0;
  border: 0;
  border-radius: 0;
  background: transparent;
  cursor: crosshair;
}
</style>
