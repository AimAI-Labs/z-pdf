<script setup lang="ts">
import { computed, inject, shallowRef, toRef, useTemplateRef, watch } from "vue";
import type { PdfDocument, Viewport } from "@/lib/pdfjs";
import type {
  PageGeometry,
  SignaturePlacement,
  SignatureRegionInfo,
  StreamEvent,
  StreamTextEvent,
} from "../api";
import { extractTextBlocks, type TextBlock } from "../edit/textBlocks";
import PdfTextEditLayer from "../edit/PdfTextEditLayer.vue";
import { hitTestStreamEvent } from "../streamSearch";
import PdfPageGuidesOverlay from "./PdfPageGuidesOverlay.vue";
import PdfPageOverlayLayer from "./PdfPageOverlayLayer.vue";
import PdfPageRuler from "./PdfPageRuler.vue";
import {
  GUIDE_GUTTER,
  buildRulerTicks,
  clientPointToPdf,
  getHorizontalAxis,
  type PageMarker,
} from "./pdfCoords";
import { type InspectedControl, PREVIEW_OVERLAY_KEY } from "./previewContext";
import { usePdfPageRenderer } from "./usePdfPageRenderer";
import { fitPreviewPage, pageContentWidth } from "./previewPageGeometry";

const props = defineProps<{
  pdfDocument: PdfDocument;
  pageNumber: number;
  zoom: number;
  availableWidth: number;
  visible: boolean;
  fallbackAspectRatio?: number;
  markers: readonly PageMarker[];
  xrayMarkers?: readonly PageMarker[];
  pageGeometry?: PageGeometry;
  signatureRegions?: readonly SignatureRegionInfo[];
  placement?: SignaturePlacement;
  streamEvents?: readonly StreamEvent[];
}>();

const emit = defineEmits<{
  viewport: [payload: { pageNumber: number; viewport: Viewport | undefined; ready: boolean }];
}>();

const overlay = inject(PREVIEW_OVERLAY_KEY)!;

const paper = useTemplateRef<HTMLElement>("paper");
const textBlocks = shallowRef<TextBlock[]>([]);
const cursor = shallowRef<{ x: number; y: number; px: number; py: number }>();
const pinnedPoint = shallowRef<{ x: number; y: number }>();
const hoveredStreamIndex = shallowRef<number>();
let scrolledXfaToken = 0;

function clearStreamHover() {
  if (hoveredStreamIndex.value !== undefined) {
    hoveredStreamIndex.value = undefined;
    overlay.onStreamHover(undefined);
  }
}

const { viewport, displayViewport, pageReady, renderError, getXfaFieldInfo } = usePdfPageRenderer({
  pdfDocument: toRef(props, "pdfDocument"),
  pageNumber: toRef(props, "pageNumber"),
  zoom: toRef(props, "zoom"),
  availableWidth: toRef(props, "availableWidth"),
  visible: toRef(props, "visible"),
  showGuides: overlay.showGuides,
  paper,
  ocgVisibility: overlay.ocgVisibility,
  documentSlide: overlay.documentSlide,
  onViewport: (payload) => emit("viewport", payload),
  onBeforeRender: () => {
    cursor.value = undefined;
  },
  textEditEnabled: computed(() => overlay.textEdit.enabled.value),
  onTextBlocks: (pageNumber, items) => {
    textBlocks.value = extractTextBlocks(pageNumber - 1, items);
    overlay.textEdit.registerBlocks(pageNumber - 1, textBlocks.value);
  },
});

watch([() => props.pdfDocument, () => props.pageNumber], () => {
  textBlocks.value = [];
});

const guidePoint = computed(() => {
  const point = pinnedPoint.value;
  const view = viewport.value;
  if (!point || !view) return cursor.value;
  const [px, py] = view.convertToViewportPoint(point.x, point.y);
  if (px === undefined || py === undefined) return undefined;
  return { ...point, px, py };
});

watch([overlay.pinGuidesEnabled, () => props.pdfDocument, () => props.pageNumber], () => {
  pinnedPoint.value = undefined;
});

watch([overlay.streamSyncEnabled, () => props.streamEvents, pageReady], clearStreamHover);

watch(
  [paper, pageReady, overlay.xfaTarget],
  ([target, ready, field], _, onCleanup) => {
    if (!target || !ready || !field || field.pageNumber !== props.pageNumber) return;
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
  if (displayViewport.value) {
    return { width: displayViewport.value.width, height: displayViewport.value.height };
  }
  const contentWidth = Math.max(
    1,
    pageContentWidth(props.availableWidth, overlay.showGuides.value),
  );
  return fitPreviewPage(contentWidth, props.zoom, props.fallbackAspectRatio);
});

const paperScaleStyle = computed(() => {
  const rendered = viewport.value;
  const displayed = displayViewport.value;
  if (!rendered || !displayed || displayed === rendered || rendered.width <= 0) {
    return undefined;
  }
  const ratio = displayed.width / rendered.width;
  return {
    inset: "auto",
    top: "0px",
    left: "0px",
    width: `${rendered.width}px`,
    height: `${rendered.height}px`,
    transform: `scale(${ratio})`,
    transformOrigin: "0 0",
  };
});

const horizontalAxis = computed(() => {
  const view = displayViewport.value;
  return view ? getHorizontalAxis(view) : "x";
});

const horizontalTicks = computed(() => {
  const view = displayViewport.value;
  if (!overlay.showGuides.value || !view) return [];
  return buildRulerTicks(view, horizontalAxis.value, 0);
});

const verticalTicks = computed(() => {
  const view = displayViewport.value;
  if (!overlay.showGuides.value || !view) return [];
  return buildRulerTicks(view, horizontalAxis.value === "x" ? "y" : "x", 1);
});

function pointerToPdf(event: MouseEvent) {
  const view = viewport.value;
  const bounds = paper.value?.getBoundingClientRect();
  if (!view || !bounds || !pageReady.value) return undefined;
  return clientPointToPdf(event.clientX, event.clientY, bounds, view, { requireInside: true });
}

function trackCursor(event: MouseEvent) {
  const guides = overlay.showGuides.value;
  const sync = overlay.streamSyncEnabled.value;
  if (!guides && !sync) {
    cursor.value = undefined;
    clearStreamHover();
    return;
  }
  const point = pointerToPdf(event);
  cursor.value = guides ? point : undefined;

  if (!sync || !point || !props.streamEvents?.length) {
    clearStreamHover();
    return;
  }
  const hit = hitTestStreamEvent(props.streamEvents, point.x, point.y);
  if (hit?.index === hoveredStreamIndex.value) return;
  hoveredStreamIndex.value = hit?.index;
  overlay.onStreamHover(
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

function elementPdfRect(element: Element): readonly [number, number, number, number] | undefined {
  const view = viewport.value;
  const bounds = paper.value?.getBoundingClientRect();
  const rect = element.getBoundingClientRect();
  if (!view || !bounds || !bounds.width || !bounds.height || !rect.width || !rect.height) {
    return undefined;
  }
  const corners: readonly (readonly [number, number])[] = [
    [rect.left, rect.top],
    [rect.right, rect.top],
    [rect.right, rect.bottom],
    [rect.left, rect.bottom],
  ];
  const xs: number[] = [];
  const ys: number[] = [];
  for (const [clientX, clientY] of corners) {
    const px = ((clientX - bounds.left) * view.width) / bounds.width;
    const py = ((clientY - bounds.top) * view.height) / bounds.height;
    const [x, y] = view.convertToPdfPoint(px, py);
    if (x === undefined || y === undefined || !Number.isFinite(x) || !Number.isFinite(y)) {
      return undefined;
    }
    xs.push(x);
    ys.push(y);
  }
  return [Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys)];
}

function collectControlCandidates(event: MouseEvent, x: number, y: number): InspectedControl[] {
  const candidates: InspectedControl[] = [];
  // 标记层按数组顺序渲染，后渲染的控件位于上层；逆序遍历得到从上到下的点击层级。
  const markers = props.xrayMarkers?.length ? props.xrayMarkers : props.markers;
  for (let index = markers.length - 1; index >= 0; index--) {
    const marker = markers[index];
    if (!marker?.rect || marker.rect.length < 4) continue;
    const [x1 = 0, y1 = 0, x2 = 0, y2 = 0] = marker.rect;
    if (
      x < Math.min(x1, x2) ||
      x > Math.max(x1, x2) ||
      y < Math.min(y1, y2) ||
      y > Math.max(y1, y2)
    ) {
      continue;
    }
    candidates.push({
      key: `field:${index}`,
      pageNumber: props.pageNumber,
      name: marker.name,
      kind: marker.kind,
      rect: marker.rect,
      source: "field",
    });
  }

  if (props.pdfDocument.isPureXfa && typeof document.elementsFromPoint === "function") {
    const seen = new Set<Element>();
    for (const element of document.elementsFromPoint(event.clientX, event.clientY)) {
      const fieldEl = element.closest<HTMLElement>(".xfaField, .xfaExclgroup");
      if (!fieldEl || seen.has(fieldEl)) continue;
      seen.add(fieldEl);
      const elementId = fieldEl.dataset.elementId ?? fieldEl.getAttribute("data-element-id") ?? "";
      const info = elementId ? getXfaFieldInfo(elementId) : undefined;
      const rect = elementPdfRect(fieldEl);
      if (!rect) continue;
      candidates.push({
        key: `xfa:${elementId || seen.size}`,
        pageNumber: props.pageNumber,
        name: info?.name || "XFA 控件",
        rect,
        source: "xfa",
      });
    }
  }
  return candidates;
}

function pickControlCandidate(
  candidates: readonly InspectedControl[],
): InspectedControl | undefined {
  if (!candidates.length) return undefined;
  const current = overlay.inspectedControl.value;
  if (current && current.pageNumber === props.pageNumber && current.key) {
    const index = candidates.findIndex((candidate) => candidate.key === current.key);
    if (index >= 0) return candidates[(index + 1) % candidates.length];
  }
  return candidates[0];
}

function findTextRunAt(x: number, y: number): StreamTextEvent | undefined {
  let best: StreamTextEvent | undefined;
  let bestArea = Number.POSITIVE_INFINITY;
  let bestIndex = -1;
  for (const event of props.streamEvents ?? []) {
    if (event.type !== "TEXT" || !event.rect || event.rect.length < 4) continue;
    const [x1 = 0, y1 = 0, x2 = 0, y2 = 0] = event.rect;
    const minX = Math.min(x1, x2);
    const maxX = Math.max(x1, x2);
    const minY = Math.min(y1, y2);
    const maxY = Math.max(y1, y2);
    if (x < minX || x > maxX || y < minY || y > maxY) continue;
    const area = (maxX - minX) * (maxY - minY);
    if (area < bestArea - 1e-3 || (Math.abs(area - bestArea) <= 1e-3 && event.index > bestIndex)) {
      best = event;
      bestArea = area;
      bestIndex = event.index;
    }
  }
  return best;
}

function handlePageDoubleClick(event: MouseEvent) {
  if (!overlay.xray.value.textRuns || overlay.textEdit.enabled.value) return;
  if (overlay.picking.value || !pageReady.value || renderError.value) return;
  const point = pointerToPdf(event);
  if (!point) return;

  const candidates = collectControlCandidates(event, point.x, point.y);
  if (candidates.length) {
    const target = pickControlCandidate(candidates);
    if (target) overlay.onInspectControl(target);
    return;
  }

  const run = findTextRunAt(point.x, point.y);
  if (!run?.rect) return;
  const text = run.text.trim().replace(/\s+/g, " ");
  const preview = text.length > 28 ? `${text.slice(0, 28)}…` : text;
  overlay.onInspectControl({
    key: `text-run:${run.index}`,
    pageNumber: props.pageNumber,
    name: preview ? `“${preview}”` : `文本切片 #${run.index}`,
    rect: run.rect,
    source: "text-run",
    fontName: run.fontName,
  });
}

function toggleGuidePin(event: MouseEvent) {
  if (!overlay.showGuides.value || !overlay.pinGuidesEnabled.value) return;
  const point = pointerToPdf(event);
  if (!point) return;
  event.preventDefault();
  cursor.value = point;
  pinnedPoint.value = pinnedPoint.value ? undefined : { x: point.x, y: point.y };
}

function handlePageClick(event: MouseEvent) {
  if (overlay.textEdit.enabled.value) return;
  if (overlay.picking.value || !pageReady.value || renderError.value) return;
  if (
    overlay.pinGuidesEnabled.value &&
    event instanceof PointerEvent &&
    event.pointerType === "touch"
  ) {
    toggleGuidePin(event);
    return;
  }
  const selection = window.getSelection();
  if (selection && !selection.isCollapsed && selection.toString().length > 0) return;

  if (props.pdfDocument.isPureXfa) {
    const fieldEl =
      event.target instanceof Element
        ? event.target.closest<HTMLElement>(".xfaField, .xfaExclgroup")
        : null;
    const elementId = fieldEl?.dataset.elementId ?? fieldEl?.getAttribute("data-element-id");
    if (elementId) {
      const info = getXfaFieldInfo(elementId);
      overlay.onXfaSelect({
        pageNumber: props.pageNumber,
        elementId,
        name: info?.name ?? "",
        somPath: info?.somPath ?? "",
      });
    }
    return;
  }

  if (!overlay.streamSyncEnabled.value || !props.streamEvents?.length) return;
  const point = pointerToPdf(event);
  if (!point) return;
  const hit = hitTestStreamEvent(props.streamEvents, point.x, point.y);
  if (!hit?.rect) return;
  overlay.onStreamSelect({
    pageNumber: props.pageNumber,
    eventIndex: hit.index,
    rect: hit.rect,
    kind: hit.type,
  });
}
</script>

<template>
  <div class="preview-page-unit">
    <p v-if="renderError" class="mb-1 text-center text-xs text-muted-foreground" role="status">
      第 {{ pageNumber }} 页：{{ renderError }}
    </p>
    <div
      class="preview-frame"
      :style="{
        '--page-w': boxSize.width + 'px',
        '--page-h': boxSize.height + 'px',
        '--guide-w': (overlay.showGuides.value ? GUIDE_GUTTER : 0) + 'px',
        '--guide-h': overlay.showGuides.value ? '20px' : '0px',
      }"
      @mousemove="trackCursor"
      @mouseleave="handleFrameMouseLeave"
    >
      <span class="ruler-corner"></span>
      <PdfPageRuler
        v-if="overlay.showGuides.value && displayViewport"
        side="top"
        :width="displayViewport.width"
        :height="displayViewport.height"
        :ticks="horizontalTicks"
      />
      <span v-else></span>
      <span class="ruler-corner"></span>

      <PdfPageRuler
        v-if="overlay.showGuides.value && displayViewport"
        side="left"
        :width="displayViewport.width"
        :height="displayViewport.height"
        :ticks="verticalTicks"
      />
      <span v-else></span>

      <div
        class="preview-page apple-product-shadow ring-1 ring-foreground/[0.06]"
        :class="{ 'cursor-pointer': hoveredStreamIndex !== undefined }"
        :style="{ width: boxSize.width + 'px', height: boxSize.height + 'px' }"
        @click="handlePageClick"
        @dblclick="handlePageDoubleClick"
        @contextmenu="toggleGuidePin"
      >
        <div class="preview-paper-clip">
          <div ref="paper" class="preview-paper" :style="paperScaleStyle"></div>
        </div>
        <PdfPageOverlayLayer
          :page-number="pageNumber"
          :viewport="displayViewport"
          :page-ready="pageReady"
          :render-error="renderError"
          :markers="markers"
          :xray-markers="xrayMarkers"
          :page-geometry="pageGeometry"
          :stream-events="streamEvents"
          :signature-regions="signatureRegions"
          :placement="placement"
          :paper="paper"
        />
        <PdfPageGuidesOverlay
          v-if="pageReady && !renderError && overlay.showGuides.value && viewport && guidePoint"
          :viewport="viewport"
          :guide-point="guidePoint"
        />
        <PdfTextEditLayer
          :page-number="pageNumber"
          :viewport="displayViewport"
          :page-ready="pageReady"
          :render-error="renderError"
          :paper="paper"
          :blocks="textBlocks"
        />
      </div>

      <PdfPageRuler
        v-if="overlay.showGuides.value && displayViewport"
        side="right"
        :width="displayViewport.width"
        :height="displayViewport.height"
        :ticks="verticalTicks"
      />
      <span v-else></span>

      <span class="ruler-corner"></span>
      <PdfPageRuler
        v-if="overlay.showGuides.value && displayViewport"
        side="bottom"
        :width="displayViewport.width"
        :height="displayViewport.height"
        :ticks="horizontalTicks"
      />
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
  grid-template-columns: var(--guide-w) var(--page-w) var(--guide-w);
  grid-template-rows: var(--guide-h) var(--page-h) var(--guide-h);
  width: max-content;
  margin-inline: auto;
}
.preview-frame > * {
  min-width: 0;
  min-height: 0;
}
.preview-paper-clip {
  position: absolute;
  inset: 0;
  overflow: hidden;
}
.preview-paper {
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
</style>
