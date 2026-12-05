<script setup lang="ts">
import { computed, nextTick, ref, shallowRef, useTemplateRef, watch } from "vue";
import type { SignaturePlacement, StreamEvent, StreamHighlight } from "./api";
import { loadPdfModule, type PdfDocument, type Viewport } from "./pdfjs";
import { formatSignatureRegion } from "./signatureRegion";
import { hitTestStreamEvent } from "./streamSearch";
import { collectXfaPageFieldMap, type XfaCanvasFieldInfo } from "./xfaLocate";

export interface PageMarker {
  name: string;
  pageIndex?: number;
  rect: readonly number[];
}

const props = defineProps<{
  pdfDocument: PdfDocument;
  pageNumber: number;
  zoom: number;
  availableWidth: number;
  visible: boolean;
  fallbackSize?: { width: number; height: number };
  showGuides: boolean;
  pinGuidesEnabled: boolean;
  markers: readonly PageMarker[];
  activeField?: string | null;
  placement?: SignaturePlacement;
  picking: boolean;
  firstCorner?: readonly [number, number];
  streamHighlight?: StreamHighlight & { key?: string };
  streamHover?: StreamHighlight & { key?: string };
  streamEvents?: readonly StreamEvent[];
  streamSyncEnabled?: boolean;
  streamScrollToken?: number;
  streamFlashToken?: number;
  xfaTarget?: { elementId: string; token: number };
}>();

const emit = defineEmits<{
  viewport: [payload: { pageNumber: number; viewport: Viewport | undefined; ready: boolean }];
  field: [string];
  "pick-corner": [payload: { pageNumber: number; viewport: Viewport; x: number; y: number }];
  "open-coordinate-form": [pageNumber: number];
  "cancel-picking": [];
  "stream-hover": [(StreamHighlight & { eventIndex: number }) | undefined];
  "stream-select": [StreamHighlight & { eventIndex: number }];
  "xfa-select": [payload: { pageNumber: number; elementId: string; name: string; somPath: string }];
}>();

const paper = useTemplateRef<HTMLElement>("paper");
const streamHighlightEl = useTemplateRef<HTMLElement>("streamHighlightEl");
const viewport = shallowRef<Viewport>();
const pageReady = ref(false);
const renderError = ref("");
const cursor = shallowRef<{ x: number; y: number; px: number; py: number }>();
const pinnedPoint = shallowRef<{ x: number; y: number }>();
const guidePoint = computed(() => {
  const point = pinnedPoint.value;
  const view = viewport.value;
  if (!point || !view) return cursor.value;
  const [px, py] = view.convertToViewportPoint(point.x, point.y);
  if (px === undefined || py === undefined) return undefined;
  return { ...point, px, py };
});

watch([() => props.pinGuidesEnabled, () => props.pdfDocument, () => props.pageNumber], () => {
  pinnedPoint.value = undefined;
});

const GUIDE_GUTTER = 30;
const GUIDE_BAND = 20;
let lastHoveredStreamIndex: number | undefined;
let pendingStreamScrollToken = 0;
let pendingStreamFlashToken = 0;
let streamFlashAnimation: Animation | undefined;
let scrolledXfaToken = 0;
let xfaFieldMap = new Map<string, XfaCanvasFieldInfo>();

watch(
  [paper, pageReady, () => props.xfaTarget],
  ([target, ready, field], _, onCleanup) => {
    if (!target || !ready || !field) return;
    const element = target.querySelector<HTMLElement>(
      `[data-element-id="${CSS.escape(field.elementId)}"]`,
    );
    if (!element) return;
    element.classList.add("xfa-located-field");
    if (field.token !== scrolledXfaToken) {
      element.scrollIntoView({ block: "nearest", inline: "nearest" });
      scrolledXfaToken = field.token;
    }
    onCleanup(() => element.classList.remove("xfa-located-field"));
  },
  { flush: "post" },
);

// 在页面尚未渲染或被移出渲染缓冲区时维持稳定占位高度，避免滚动条跳动。
const boxSize = computed(() => {
  if (viewport.value) {
    return { width: viewport.value.width, height: viewport.value.height };
  }
  if (props.fallbackSize) {
    return props.fallbackSize;
  }
  const usableWidth = Math.max(
    240,
    props.availableWidth - (props.showGuides ? GUIDE_GUTTER * 2 : 0),
  );
  const width = Math.min(800, usableWidth) * props.zoom;
  return { width, height: width * 1.414 };
});

watch(
  () => props.streamSyncEnabled,
  () => {
    clearStreamHover();
  },
);

watch(
  [
    () => props.pdfDocument,
    () => props.pageNumber,
    () => props.zoom,
    () => props.availableWidth,
    paper,
    () => props.visible,
    () => props.showGuides,
  ],
  (
    [document, pageNumber, magnification, availableWidth, target, visible, guides],
    [prevDoc, prevPage, prevZoom, prevWidth, , , prevGuides],
    onCleanup,
  ) => {
    renderError.value = "";
    pageReady.value = false;
    cursor.value = undefined;
    const layoutChanged =
      document !== prevDoc ||
      pageNumber !== prevPage ||
      magnification !== prevZoom ||
      availableWidth !== prevWidth ||
      guides !== prevGuides;
    if (layoutChanged) {
      viewport.value = undefined;
    }
    const usableWidth = availableWidth - (guides ? GUIDE_GUTTER * 2 : 0);
    if (!document || !target || !visible || usableWidth <= 0) {
      xfaFieldMap.clear();
      target?.replaceChildren();
      emit("viewport", { pageNumber, viewport: viewport.value, ready: false });
      return;
    }
    if (pageNumber < 1 || pageNumber > document.numPages) return;

    let cancelled = false;
    let cancelRender: (() => void) | undefined;
    let cancelText: (() => void) | undefined;
    let canvas: HTMLCanvasElement | undefined;
    onCleanup(() => {
      cancelled = true;
      cancelText?.();
      cancelRender?.();
      if (canvas && !cancelRender) releaseCanvas(canvas);
      xfaFieldMap.clear();
      target.replaceChildren();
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
        const scale = Math.min(1.5, usableWidth / initial.width) * magnification;
        const view = page.getViewport({ scale: Math.min(scale, 6400 / maxDimension) });
        if (
          !Number.isFinite(view.width) ||
          !Number.isFinite(view.height) ||
          view.width < 1 ||
          view.height < 1
        ) {
          throw new Error("Invalid page size");
        }

        if (document.isPureXfa) {
          const xfaHtml = await page.getXfa();
          if (cancelled) return;
          if (!xfaHtml) throw new Error("Missing XFA page layout");

          xfaFieldMap = collectXfaPageFieldMap(xfaHtml);
          const layer = window.document.createElement("div");
          const fields = window.document.createElement("fieldset");
          fields.disabled = true;
          fields.className = "xfa-preview";
          fields.setAttribute("aria-label", "动态 XFA 表单（只读）");
          fields.append(layer);
          pdf.XfaLayer.render({ div: layer, xfaHtml, viewport: view.clone({ dontFlip: true }) });
          target.replaceChildren(fields);
          viewport.value = view;
          pageReady.value = true;
          emit("viewport", { pageNumber, viewport: view, ready: true });
          return;
        }

        canvas = window.document.createElement("canvas");
        canvas.setAttribute("aria-hidden", "true");
        const text = window.document.createElement("div");
        text.className = "pdf-text";
        target.replaceChildren(canvas, text);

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
        emit("viewport", { pageNumber, viewport: view, ready: false });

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
        emit("viewport", { pageNumber, viewport: view, ready: true });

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
          if (import.meta.env.DEV) {
            console.error(
              document.isPureXfa
                ? "[PdfPageView] XFA render failed"
                : "[PdfPageView] render failed",
              error,
            );
          }
          pageReady.value = false;
          renderError.value = document.isPureXfa ? "此动态 XFA 页面无法预览。" : "此页无法预览。";
          emit("viewport", { pageNumber, viewport: viewport.value, ready: false });
        }
      } finally {
        if (canvas && (cancelled || renderError.value)) releaseCanvas(canvas);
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

const overlays = computed(() => {
  const view = viewport.value;
  if (!view) return [];
  return props.markers.map((marker, index) => ({
    ...marker,
    key: index,
    style: rectangleStyle(view, marker.rect),
  }));
});

const stamp = computed(() => {
  const view = viewport.value;
  const placement = props.placement;
  if (!view || placement?.pageIndex !== props.pageNumber - 1) return undefined;

  const style = rectangleStyle(view, placement.rect);
  return {
    style,
    readout: formatSignatureRegion(placement.rect),
    readoutStyle: {
      left: `min(${style.left}, max(0px, 100% - 15rem))`,
      top: `max(0px, ${style.top} - 2.25rem)`,
    },
  };
});

const pickedCorner = computed(() => {
  const view = viewport.value;
  const corner = props.firstCorner;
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

const streamHoverBox = computed(() => {
  const view = viewport.value;
  const hover = props.streamHover;
  if (!view || !hover || hover.pageNumber !== props.pageNumber) return undefined;
  if (
    props.streamHighlight &&
    props.streamHighlight.pageNumber === hover.pageNumber &&
    props.streamHighlight.key &&
    hover.key &&
    props.streamHighlight.key === hover.key
  ) {
    return undefined;
  }
  return {
    kind: hover.kind,
    style: rectangleStyle(view, hover.rect, 2),
  };
});

watch(
  () => props.streamScrollToken,
  (token) => {
    if (token) pendingStreamScrollToken = token;
  },
);

watch(
  [() => props.streamScrollToken, pageReady, streamBox],
  async ([token, ready, box]) => {
    if (!token || token !== pendingStreamScrollToken || !ready || !box) return;
    pendingStreamScrollToken = 0;
    await nextTick();
    streamHighlightEl.value?.scrollIntoView({ block: "nearest", inline: "nearest" });
  },
  { flush: "post" },
);

watch(
  () => props.streamFlashToken,
  (token) => {
    if (token) pendingStreamFlashToken = token;
  },
);

watch(
  [() => props.streamFlashToken, pageReady, streamBox],
  async ([token, ready, box]) => {
    if (!token || token !== pendingStreamFlashToken || !ready || !box) return;
    pendingStreamFlashToken = 0;
    await nextTick();
    flashStreamHighlight();
  },
  { flush: "post" },
);

function flashStreamHighlight() {
  const el = streamHighlightEl.value;
  if (!el) return;
  if (
    typeof window !== "undefined" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  ) {
    return;
  }
  streamFlashAnimation?.cancel();
  streamFlashAnimation = el.animate(
    [
      { opacity: 1 },
      { opacity: 0.15 },
      { opacity: 1 },
      { opacity: 0.15 },
      { opacity: 1 },
      { opacity: 0.15 },
      { opacity: 1 },
    ],
    { duration: 900, easing: "ease-in-out" },
  );
}

function streamTone(kind: StreamHighlight["kind"]): "image" | "line" | "text" {
  if (kind === "TEXT") return "text";
  if (kind === "LINE" || kind === "PATH") return "line";
  return "image";
}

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

// 页面旋转后屏幕水平/垂直方向对应的 PDF 轴会互换，先按实际变换结果判定。
const horizontalAxis = computed<"x" | "y">(() => {
  const view = viewport.value;
  if (!view) return "x";
  const [minX = 0, minY = 0, maxX = 0, maxY = 0] = view.viewBox;
  const origin = view.convertToViewportPoint(minX, minY)[0] ?? 0;
  const alongX = view.convertToViewportPoint(maxX, minY)[0] ?? 0;
  const alongY = view.convertToViewportPoint(minX, maxY)[0] ?? 0;
  return Math.abs(alongX - origin) >= Math.abs(alongY - origin) ? "x" : "y";
});

interface Tick {
  value: number;
  pixel: number;
  major: boolean;
  label: string;
}

function formatTick(value: number) {
  return Number.isInteger(value) ? String(value) : value.toFixed(1);
}

function buildTicks(view: Viewport, axis: "x" | "y", component: 0 | 1): Tick[] {
  const [minX = 0, minY = 0, maxX = 0, maxY = 0] = view.viewBox;
  const min = axis === "x" ? minX : minY;
  const max = axis === "x" ? maxX : maxY;
  const span = max - min;
  if (!Number.isFinite(span) || span <= 0) return [];
  const perUnit = (component === 0 ? view.width : view.height) / span;
  if (!Number.isFinite(perUnit) || perUnit <= 0) return [];

  const steps = [1, 2, 5, 10, 20, 25, 50, 100, 200, 500, 1000];
  const major = steps.find((step) => step * perUnit >= 64) ?? 1000;
  const minor = [major / 5, major / 2].find((step) => step * perUnit >= 6) ?? major;

  const ticks: Tick[] = [];
  const start = Math.ceil(min / minor - 1e-9) * minor;
  for (let value = start; value <= max + 1e-6 && ticks.length < 2000; value += minor) {
    const point =
      axis === "x"
        ? view.convertToViewportPoint(value, minY)
        : view.convertToViewportPoint(minX, value);
    const pixel = point[component];
    if (!Number.isFinite(pixel)) continue;
    const ratio = value / major;
    ticks.push({
      value,
      pixel,
      major: Math.abs(ratio - Math.round(ratio)) < 1e-6,
      label: formatTick(Number(value.toFixed(3))),
    });
  }
  return ticks;
}

const horizontalTicks = computed(() => {
  const view = viewport.value;
  return view ? buildTicks(view, horizontalAxis.value, 0) : [];
});

const verticalTicks = computed(() => {
  const view = viewport.value;
  return view ? buildTicks(view, horizontalAxis.value === "x" ? "y" : "x", 1) : [];
});

const readoutStyle = computed(() => {
  const point = guidePoint.value;
  const view = viewport.value;
  if (!point || !view) return {};
  const flipX = point.px > view.width - 160;
  const flipY = point.py > view.height - 40;
  return {
    left: `${point.px + (flipX ? -10 : 10)}px`,
    top: `${point.py + (flipY ? -10 : 10)}px`,
    transform: `translate(${flipX ? "-100%" : "0"}, ${flipY ? "-100%" : "0"})`,
  };
});

const readoutText = computed(() => {
  const point = guidePoint.value;
  if (!point) return "";
  return `X ${point.x.toFixed(1)} · Y ${point.y.toFixed(1)}`;
});

function pointerToPdf(event: MouseEvent) {
  const view = viewport.value;
  const bounds = paper.value?.getBoundingClientRect();
  if (!view || !bounds?.width || !bounds.height || !pageReady.value) {
    return undefined;
  }
  const px = ((event.clientX - bounds.left) * view.width) / bounds.width;
  const py = ((event.clientY - bounds.top) * view.height) / bounds.height;
  if (px < 0 || py < 0 || px > view.width || py > view.height) {
    return undefined;
  }
  const [x, y] = view.convertToPdfPoint(px, py);
  if (x === undefined || y === undefined || !Number.isFinite(x) || !Number.isFinite(y)) {
    return undefined;
  }
  return { x, y, px, py };
}

function clearStreamHover() {
  if (lastHoveredStreamIndex !== undefined) {
    lastHoveredStreamIndex = undefined;
    emit("stream-hover", undefined);
  }
}

function trackCursor(event: MouseEvent) {
  if (!props.showGuides && !props.streamSyncEnabled) {
    cursor.value = undefined;
    clearStreamHover();
    return;
  }
  const point = pointerToPdf(event);
  cursor.value = props.showGuides ? point : undefined;

  if (!props.streamSyncEnabled || !point || !props.streamEvents?.length) {
    clearStreamHover();
    return;
  }
  const hit = hitTestStreamEvent(props.streamEvents, point.x, point.y);
  if (hit?.index === lastHoveredStreamIndex) return;
  lastHoveredStreamIndex = hit?.index;
  emit(
    "stream-hover",
    hit?.rect
      ? {
          pageNumber: props.pageNumber,
          eventIndex: hit.index,
          rect: hit.rect,
          kind: hit.type,
        }
      : undefined,
  );
}

function handleFrameMouseLeave() {
  cursor.value = undefined;
  clearStreamHover();
}

function toggleGuidePin(event: MouseEvent) {
  if (!props.showGuides || !props.pinGuidesEnabled || event.button !== 2) return;
  const point = pointerToPdf(event);
  if (!point) return;
  event.preventDefault();
  cursor.value = point;
  pinnedPoint.value = pinnedPoint.value ? undefined : { x: point.x, y: point.y };
}

function handlePageClick(event: MouseEvent) {
  if (props.picking || !pageReady.value || renderError.value) return;
  const selection = window.getSelection();
  if (selection && !selection.isCollapsed && selection.toString().length > 0) return;

  if (props.pdfDocument.isPureXfa) {
    const fieldEl =
      event.target instanceof Element
        ? event.target.closest<HTMLElement>(".xfaField, .xfaExclgroup")
        : null;
    const elementId = fieldEl?.dataset.elementId ?? fieldEl?.getAttribute("data-element-id");
    if (elementId) {
      const info = xfaFieldMap.get(elementId);
      emit("xfa-select", {
        pageNumber: props.pageNumber,
        elementId,
        name: info?.name ?? "",
        somPath: info?.somPath ?? "",
      });
    }
    return;
  }

  if (!props.streamSyncEnabled || !props.streamEvents?.length) return;
  const point = pointerToPdf(event);
  if (!point) return;
  const hit = hitTestStreamEvent(props.streamEvents, point.x, point.y);
  if (!hit?.rect) return;
  emit("stream-select", {
    pageNumber: props.pageNumber,
    eventIndex: hit.index,
    rect: hit.rect,
    kind: hit.type,
  });
}

function selectCorner(event: MouseEvent) {
  const view = viewport.value;
  const bounds = paper.value?.getBoundingClientRect();
  if (!view || !bounds || !bounds.width || !bounds.height || !pageReady.value) return;
  if (event.detail === 0) {
    emit("open-coordinate-form", props.pageNumber);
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
  emit("pick-corner", {
    pageNumber: props.pageNumber,
    viewport: view,
    x: clampedX,
    y: clampedY,
  });
}

function selectMarker(marker: PageMarker, event: MouseEvent) {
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
  <div class="preview-page-unit">
    <p v-if="renderError" class="mb-1 text-center text-xs text-muted-foreground" role="status">
      第 {{ pageNumber }} 页：{{ renderError }}
    </p>
    <!-- PDF 图层与章位坐标遵循红线：禁止任何位移动画或缩放过渡 -->
    <div
      class="preview-frame"
      :style="{ '--page-w': boxSize.width + 'px', '--page-h': boxSize.height + 'px' }"
      @mousemove="trackCursor"
      @mouseleave="handleFrameMouseLeave"
    >
      <span class="ruler-corner"></span>
      <svg
        v-if="showGuides && viewport"
        class="ruler ruler-top"
        :width="viewport.width"
        :height="GUIDE_BAND"
        aria-hidden="true"
      >
        <g v-for="tick in horizontalTicks" :key="tick.value">
          <line
            :x1="tick.pixel"
            :x2="tick.pixel"
            :y1="GUIDE_BAND"
            :y2="GUIDE_BAND - (tick.major ? 12 : 6)"
          />
          <text v-if="tick.major" :x="tick.pixel + 3" :y="GUIDE_BAND - 14">{{ tick.label }}</text>
        </g>
      </svg>
      <span v-else></span>
      <span class="ruler-corner"></span>

      <svg
        v-if="showGuides && viewport"
        class="ruler ruler-left"
        :width="GUIDE_GUTTER"
        :height="viewport.height"
        aria-hidden="true"
      >
        <g v-for="tick in verticalTicks" :key="tick.value">
          <line
            :x1="GUIDE_GUTTER"
            :x2="GUIDE_GUTTER - (tick.major ? 12 : 6)"
            :y1="tick.pixel"
            :y2="tick.pixel"
          />
          <text v-if="tick.major" :x="3" :y="tick.pixel - 3">{{ tick.label }}</text>
        </g>
      </svg>
      <span v-else></span>

      <div
        class="preview-page apple-product-shadow ring-1 ring-foreground/[0.06]"
        :style="{ width: boxSize.width + 'px', height: boxSize.height + 'px' }"
        @click="handlePageClick"
        @contextmenu="toggleGuidePin"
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
            v-if="streamHoverBox"
            class="stream-hover"
            :class="`stream-hover-${streamTone(streamHoverBox.kind)}`"
            :style="streamHoverBox.style"
            aria-hidden="true"
          ></span>
          <span
            v-if="streamBox"
            ref="streamHighlightEl"
            class="stream-highlight"
            :class="`stream-highlight-${streamTone(streamBox.kind)}`"
            :style="streamBox.style"
            aria-hidden="true"
          ></span>
          <template v-if="stamp">
            <span class="signature-placement" :style="stamp.style" aria-hidden="true"></span>
            <span
              class="guide-readout signature-region-readout"
              :style="stamp.readoutStyle"
              aria-hidden="true"
            >
              <span class="block">签章区域 · PDF 坐标</span>
              {{ stamp.readout }}
            </span>
          </template>
          <span
            v-if="pickedCorner"
            class="placement-corner"
            :style="pickedCorner"
            aria-hidden="true"
          ></span>
          <template v-if="showGuides && guidePoint">
            <span
              class="guide-line guide-h"
              :style="{ top: guidePoint.py + 'px' }"
              aria-hidden="true"
            ></span>
            <span
              class="guide-line guide-v"
              :style="{ left: guidePoint.px + 'px' }"
              aria-hidden="true"
            ></span>
            <span class="guide-readout" :style="readoutStyle" aria-hidden="true">{{
              readoutText
            }}</span>
          </template>
          <button
            v-if="picking"
            type="button"
            class="placement-surface"
            tabindex="-1"
            :aria-label="`在第 ${pageNumber} 页选取章位角点`"
            @click="selectCorner"
            @keydown.esc.stop.prevent="emit('cancel-picking')"
          ></button>
        </template>
      </div>

      <svg
        v-if="showGuides && viewport"
        class="ruler ruler-right"
        :width="GUIDE_GUTTER"
        :height="viewport.height"
        aria-hidden="true"
      >
        <g v-for="tick in verticalTicks" :key="tick.value">
          <line :x1="0" :x2="tick.major ? 12 : 6" :y1="tick.pixel" :y2="tick.pixel" />
          <text v-if="tick.major" :x="GUIDE_GUTTER - 3" :y="tick.pixel - 3" text-anchor="end">
            {{ tick.label }}
          </text>
        </g>
      </svg>
      <span v-else></span>

      <span class="ruler-corner"></span>
      <svg
        v-if="showGuides && viewport"
        class="ruler ruler-bottom"
        :width="viewport.width"
        :height="GUIDE_BAND"
        aria-hidden="true"
      >
        <g v-for="tick in horizontalTicks" :key="tick.value">
          <line :x1="tick.pixel" :x2="tick.pixel" :y1="0" :y2="tick.major ? 12 : 6" />
          <text v-if="tick.major" :x="tick.pixel + 3" :y="GUIDE_BAND - 4">{{ tick.label }}</text>
        </g>
      </svg>
      <span v-else></span>
      <span class="ruler-corner"></span>
    </div>
  </div>
</template>

<style scoped>
.preview-page-unit {
  width: max-content;
  margin-inline: auto;
}
.preview-page {
  position: relative;
  background: white;
}
.preview-frame {
  display: grid;
  grid-template-columns: 30px var(--page-w, auto) 30px;
  grid-template-rows: 20px var(--page-h, auto) 20px;
  width: max-content;
  margin-inline: auto;
}
.preview-frame > * {
  min-width: 0;
  min-height: 0;
}
.ruler {
  display: block;
  overflow: visible;
  color: var(--muted-foreground);
}
.ruler line {
  stroke: currentColor;
  stroke-width: 1;
  shape-rendering: crispEdges;
}
.ruler text {
  font-size: 9px;
  line-height: 1;
  fill: currentColor;
  font-variant-numeric: tabular-nums;
}
.guide-line {
  position: absolute;
  pointer-events: none;
  background: rgb(0 102 204 / 65%);
}
.guide-h {
  left: 0;
  right: 0;
  height: 1px;
}
.guide-v {
  top: 0;
  bottom: 0;
  width: 1px;
}
.guide-readout {
  position: absolute;
  padding: 2px 8px;
  border-radius: 9999px;
  font-size: 11px;
  line-height: 1.4;
  white-space: nowrap;
  pointer-events: none;
  font-variant-numeric: tabular-nums;
  background: rgb(29 29 31 / 90%);
  color: #ffffff;
}
.signature-region-readout {
  max-width: min(15rem, 100%);
  white-space: normal;
  overflow-wrap: anywhere;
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
.preview-paper :deep(.xfa-preview) {
  position: absolute;
  inset: 0;
  --xfa-unfocused-field-background: none;
}

.preview-paper :deep(.xfa-preview .xfaField),
.preview-paper :deep(.xfa-preview .xfaExclgroup) {
  cursor: pointer;
}

.preview-paper :deep(.xfa-preview .xfaField:hover),
.preview-paper :deep(.xfa-preview .xfaExclgroup:hover) {
  outline: 1.5px dashed var(--primary);
  outline-offset: 1px;
  background-color: rgb(0 102 204 / 6%);
}

.preview-paper :deep(.xfa-preview input),
.preview-paper :deep(.xfa-preview textarea),
.preview-paper :deep(.xfa-preview select),
.preview-paper :deep(.xfa-preview button) {
  pointer-events: none;
}

.preview-paper :deep(.xfa-located-field) {
  outline: 2px solid var(--color-amber-600);
  outline-offset: 2px;
  background-color: color-mix(in oklab, var(--color-amber-200) 45%, transparent);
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
  background: rgb(0 102 204 / 26%);
  color: transparent;
}
.marker-layer {
  pointer-events: none;
}
.marker-layer button {
  position: absolute;
  padding: 0;
  pointer-events: auto;
  border: 1px solid rgb(0 102 204 / 45%);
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
  background: rgb(0 102 204 / 14%);
}
.signature-placement,
.stream-highlight,
.stream-hover,
.placement-corner,
.placement-surface {
  position: absolute;
}
.signature-placement,
.stream-highlight,
.stream-hover,
.placement-corner {
  pointer-events: none;
}
.stream-hover-text {
  border: 1.5px dashed #d97706;
  background: rgb(245 158 11 / 10%);
}
.stream-hover-image {
  border: 1.5px dashed #0891b2;
  background: rgb(6 182 212 / 10%);
}
.stream-hover-line {
  border: 1.5px dashed #7c3aed;
  background: rgb(124 58 237 / 10%);
}
.stream-highlight-text {
  border: 2px solid #d97706;
  background: rgb(245 158 11 / 20%);
}
.stream-highlight-image {
  border: 2px solid #0891b2;
  background: rgb(6 182 212 / 16%);
}
.stream-highlight-line {
  border: 2px solid #7c3aed;
  background: rgb(124 58 237 / 18%);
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
