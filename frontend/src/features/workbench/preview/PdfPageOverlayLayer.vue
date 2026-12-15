<script setup lang="ts">
import { computed, inject, nextTick, onBeforeUnmount, useTemplateRef, watch } from "vue";
import type { Viewport } from "@/lib/pdfjs";
import type { PageGeometry, SignaturePlacement, SignatureRegionInfo, StreamEvent } from "../api";
import { formatSignatureRegion } from "../signatureRegion";
import { clientPointToPdf, rectangleStyle, streamEventTone, type PageMarker } from "./pdfCoords";
import { PREVIEW_OVERLAY_KEY } from "./previewContext";

const props = defineProps<{
  pageNumber: number;
  viewport?: Viewport;
  pageReady: boolean;
  renderError: string;
  markers: readonly PageMarker[];
  xrayMarkers?: readonly PageMarker[];
  pageGeometry?: PageGeometry;
  streamEvents?: readonly StreamEvent[];
  signatureRegions?: readonly SignatureRegionInfo[];
  placement?: SignaturePlacement;
  paper: HTMLElement | null;
}>();

const overlay = inject(PREVIEW_OVERLAY_KEY)!;

const streamHighlightEl = useTemplateRef<HTMLElement>("streamHighlightEl");
let pendingStreamScrollToken = 0;
let pendingStreamFlashToken = 0;
let streamFlashAnimation: Animation | undefined;

const overlays = computed(() => {
  const view = props.viewport;
  if (!view) return [];
  return props.markers.map((marker, index) => ({
    ...marker,
    key: index,
    style: rectangleStyle(view, marker.rect),
  }));
});

const stamp = computed(() => {
  const view = props.viewport;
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
  const view = props.viewport;
  const corner = overlay.firstCorner.value;
  if (!view || !corner || corner.pageNumber !== props.pageNumber) return undefined;
  return rectangleStyle(view, [...corner.coords, ...corner.coords]);
});

const streamBox = computed(() => {
  const view = props.viewport;
  const highlight = overlay.streamHighlight.value;
  if (!view || !highlight || highlight.pageNumber !== props.pageNumber) return undefined;
  return {
    kind: highlight.kind,
    seal: highlight.isSeal === true,
    style: rectangleStyle(view, highlight.rect, 2),
  };
});

const streamHoverBox = computed(() => {
  const view = props.viewport;
  const hover = overlay.streamHover.value;
  const highlight = overlay.streamHighlight.value;
  if (!view || !hover || hover.pageNumber !== props.pageNumber) return undefined;
  if (
    highlight &&
    highlight.pageNumber === hover.pageNumber &&
    highlight.key &&
    hover.key &&
    highlight.key === hover.key
  ) {
    return undefined;
  }
  return {
    kind: hover.kind,
    style: rectangleStyle(view, hover.rect, 2),
  };
});

function sameRect(
  a: readonly number[] | null | undefined,
  b: readonly number[] | null | undefined,
) {
  if (!a || !b || a.length < 4 || b.length < 4) return false;
  return (
    Math.abs((a[0] ?? 0) - (b[0] ?? 0)) < 0.05 &&
    Math.abs((a[1] ?? 0) - (b[1] ?? 0)) < 0.05 &&
    Math.abs((a[2] ?? 0) - (b[2] ?? 0)) < 0.05 &&
    Math.abs((a[3] ?? 0) - (b[3] ?? 0)) < 0.05
  );
}

const xrayBoxes = computed(() => {
  const view = props.viewport;
  const geo = props.pageGeometry;
  if (!view || !geo || !overlay.xray.value.boxes) return [];
  const candidates: Array<{
    key: string;
    label: string;
    rect: readonly number[];
    cls: string;
    labelSlot: number;
  }> = [];

  const pushBox = (key: string, label: string, rect: readonly number[] | null, cls: string) => {
    if (!rect || rect.length < 4) return;
    const w = Math.round(Math.abs((rect[2] ?? 0) - (rect[0] ?? 0)));
    const h = Math.round(Math.abs((rect[3] ?? 0) - (rect[1] ?? 0)));
    const existing = candidates.find((item) => sameRect(item.rect, rect));
    if (existing) {
      existing.label = `${existing.label} / ${key}`;
      return;
    }
    candidates.push({
      key,
      label: `${label} (${w}×${h}pt)`,
      rect,
      cls,
      labelSlot: candidates.length,
    });
  };

  pushBox("MediaBox", "MediaBox", geo.mediaBox, "xray-box-media");
  pushBox("CropBox", "CropBox", geo.cropBox, "xray-box-crop");
  pushBox("TrimBox", "TrimBox", geo.trimBox, "xray-box-trim");
  pushBox("BleedBox", "BleedBox", geo.bleedBox, "xray-box-bleed");
  pushBox("ArtBox", "ArtBox", geo.artBox, "xray-box-art");

  return candidates.map((item) => ({
    ...item,
    style: rectangleStyle(view, item.rect, 2),
  }));
});

const xrayFields = computed(() => {
  const view = props.viewport;
  if (!view || !overlay.xray.value.fields) return [];
  const source = props.xrayMarkers?.length ? props.xrayMarkers : props.markers;
  return source.map((marker, index) => ({
    key: `${marker.name}-${index}`,
    name: marker.name,
    kind: marker.kind,
    style: rectangleStyle(view, marker.rect, 2),
  }));
});

const xrayTextRuns = computed(() => {
  const view = props.viewport;
  if (!view || !overlay.xray.value.textRuns || !props.streamEvents?.length) return [];
  const items: Array<{ key: number; style: ReturnType<typeof rectangleStyle> }> = [];
  for (const event of props.streamEvents) {
    if (event.type !== "TEXT" || !event.rect || event.rect.length < 4) continue;
    items.push({
      key: event.index,
      style: rectangleStyle(view, event.rect, 1),
    });
  }
  return items;
});

const xrayHotspots = computed(() => {
  const view = props.viewport;
  if (!view || !overlay.xray.value.hotspots) return [];
  const items: Array<{
    key: string;
    kind: "signature" | "annot";
    label: string;
    style: ReturnType<typeof rectangleStyle>;
  }> = [];

  for (const [idx, region] of (props.signatureRegions ?? []).entries()) {
    if (!region.rect || region.rect.length < 4) continue;
    items.push({
      key: `sig-${idx}`,
      kind: "signature",
      label: `签章域 · ${Math.round(region.width)}×${Math.round(region.height)}pt`,
      style: rectangleStyle(view, region.rect, 4),
    });
  }

  for (const event of props.streamEvents ?? []) {
    if ((event.type !== "ANNOTATION" && event.type !== "WIDGET") || !event.rect) continue;
    const tag = event.subtype ?? event.type;
    items.push({
      key: `evt-${event.index}`,
      kind: "annot",
      label: event.name ? `${tag}: ${event.name}` : tag,
      style: rectangleStyle(view, event.rect, 2),
    });
  }
  return items;
});

const probedControl = computed(() => {
  const view = props.viewport;
  const control = overlay.inspectedControl.value;
  if (
    !view ||
    !overlay.xray.value.textRuns ||
    !control ||
    control.pageNumber !== props.pageNumber
  ) {
    return undefined;
  }
  const [x1 = 0, y1 = 0, x2 = 0, y2 = 0] = control.rect;
  const [px, py] = view.convertToViewportPoint((x1 + x2) / 2, (y1 + y2) / 2);
  if (px === undefined || py === undefined || !Number.isFinite(px) || !Number.isFinite(py)) {
    return undefined;
  }
  return {
    rectStyle: rectangleStyle(view, control.rect),
    centerX: px,
    centerY: py,
  };
});

function inspectMarker(marker: PageMarker) {
  if (!overlay.xray.value.textRuns) return;
  overlay.onInspectControl({
    pageNumber: props.pageNumber,
    name: marker.name,
    kind: marker.kind,
    rect: marker.rect,
    source: "field",
  });
}

function cancelFlashAnimation() {
  streamFlashAnimation?.cancel();
  streamFlashAnimation = undefined;
}

watch(
  () => overlay.streamScrollToken.value,
  (token) => {
    if (token && overlay.streamHighlight.value?.pageNumber === props.pageNumber) {
      pendingStreamScrollToken = token;
    }
  },
);

watch(
  [() => overlay.streamScrollToken.value, () => props.pageReady, streamBox],
  async ([token, ready, box]) => {
    if (!token || token !== pendingStreamScrollToken || !ready || !box) return;
    pendingStreamScrollToken = 0;
    await nextTick();
    streamHighlightEl.value?.scrollIntoView({ block: "nearest", inline: "nearest" });
  },
  { flush: "post" },
);

watch(
  () => overlay.streamFlashToken.value,
  (token) => {
    if (token && overlay.streamHighlight.value?.pageNumber === props.pageNumber) {
      pendingStreamFlashToken = token;
    }
  },
);

watch(
  [() => overlay.streamFlashToken.value, () => props.pageReady, streamBox],
  async ([token, ready, box]) => {
    if (!token || token !== pendingStreamFlashToken || !ready || !box) return;
    pendingStreamFlashToken = 0;
    await nextTick();
    flashStreamHighlight();
  },
  { flush: "post" },
);

watch(streamBox, (box) => {
  if (!box) cancelFlashAnimation();
});

onBeforeUnmount(cancelFlashAnimation);

function flashStreamHighlight() {
  const el = streamHighlightEl.value;
  if (!el) return;
  if (
    typeof window !== "undefined" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  ) {
    return;
  }
  cancelFlashAnimation();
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

function selectCorner(event: MouseEvent) {
  const view = props.viewport;
  const bounds = props.paper?.getBoundingClientRect();
  if (!view || !bounds || !bounds.width || !bounds.height || !props.pageReady) return;
  if (event.detail === 0) {
    overlay.onOpenCoordinateForm(props.pageNumber);
    return;
  }

  const point = clientPointToPdf(event.clientX, event.clientY, bounds, view, { clamp: true });
  if (!point) return;
  overlay.onPickCorner({
    pageNumber: props.pageNumber,
    viewport: view,
    x: point.x,
    y: point.y,
  });
}

function selectMarker(marker: PageMarker, event: MouseEvent) {
  const view = props.viewport;
  const target = props.paper;
  if (event.detail > 0 && view && target) {
    const bounds = target.getBoundingClientRect();
    const point = clientPointToPdf(event.clientX, event.clientY, bounds, view);
    if (point) {
      const [xmin = 0, ymin = 0, xmax = 0, ymax = 0] = marker.rect;
      if (point.x < xmin || point.x > xmax || point.y < ymin || point.y > ymax) return;
    }
  }
  overlay.onSelectField(marker.name);
}
</script>

<template>
  <div v-if="!renderError && !overlay.picking.value" class="marker-layer">
    <button
      v-for="marker in overlays"
      :key="marker.key"
      type="button"
      :aria-label="`定位字段 ${marker.name}`"
      :title="overlay.xray.value.textRuns ? '双击查看控件定位与坐标信息' : undefined"
      :class="{ selected: marker.name === overlay.activeField.value }"
      :style="marker.style"
      @click="selectMarker(marker, $event)"
      @dblclick.stop="inspectMarker(marker)"
    ></button>
  </div>
  <template v-if="pageReady && !renderError">
    <div v-if="xrayBoxes.length" class="xray-layer" aria-hidden="true">
      <span
        v-for="box in xrayBoxes"
        :key="box.key"
        class="xray-box"
        :class="box.cls"
        :style="box.style"
      >
        <span class="xray-tag" :style="{ top: `${2 + box.labelSlot * 16}px` }">
          {{ box.label }}
        </span>
      </span>
    </div>
    <div v-if="xrayTextRuns.length" class="xray-layer" aria-hidden="true">
      <span
        v-for="run in xrayTextRuns"
        :key="run.key"
        class="xray-text-run"
        :style="run.style"
      ></span>
    </div>
    <div v-if="xrayFields.length" class="xray-layer" aria-hidden="true">
      <span v-for="field in xrayFields" :key="field.key" class="xray-field" :style="field.style">
        <span class="xray-field-label">
          {{ field.name }}
        </span>
      </span>
    </div>
    <div v-if="xrayHotspots.length" class="xray-layer" aria-hidden="true">
      <span
        v-for="spot in xrayHotspots"
        :key="spot.key"
        class="xray-hotspot"
        :class="spot.kind === 'signature' ? 'xray-hotspot-sig' : 'xray-hotspot-annot'"
        :style="spot.style"
      >
        <span class="xray-hotspot-label">{{ spot.label }}</span>
      </span>
    </div>
    <template v-if="probedControl">
      <div v-if="overlay.probeCrosshair.value" class="probe-crosshair" aria-hidden="true">
        <span class="probe-cross-h" :style="{ top: `${probedControl.centerY}px` }"></span>
        <span class="probe-cross-v" :style="{ left: `${probedControl.centerX}px` }"></span>
        <span
          class="probe-cross-dot"
          :style="{ left: `${probedControl.centerX}px`, top: `${probedControl.centerY}px` }"
        ></span>
      </div>
      <span
        v-if="overlay.probeDiagonal.value"
        class="probe-box"
        :style="probedControl.rectStyle"
        aria-hidden="true"
      >
        <svg
          class="probe-diagonals"
          viewBox="0 0 100 100"
          preserveAspectRatio="none"
          focusable="false"
        >
          <line x1="0" y1="0" x2="100" y2="100" vector-effect="non-scaling-stroke" />
          <line x1="100" y1="0" x2="0" y2="100" vector-effect="non-scaling-stroke" />
        </svg>
      </span>
    </template>
    <span
      v-if="streamHoverBox"
      class="stream-hover"
      :class="`stream-hover-${streamEventTone(streamHoverBox.kind)}`"
      :style="streamHoverBox.style"
      aria-hidden="true"
    ></span>
    <span
      v-if="streamBox"
      ref="streamHighlightEl"
      class="stream-highlight"
      :class="`stream-highlight-${streamEventTone(streamBox.kind)}`"
      :style="streamBox.style"
      aria-hidden="true"
    >
      <svg
        v-if="streamBox.seal"
        class="stream-cross"
        viewBox="0 0 100 100"
        preserveAspectRatio="none"
        focusable="false"
      >
        <line x1="0" y1="0" x2="100" y2="100" vector-effect="non-scaling-stroke" />
        <line x1="100" y1="0" x2="0" y2="100" vector-effect="non-scaling-stroke" />
      </svg>
    </span>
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
    <button
      v-if="overlay.picking.value"
      type="button"
      class="placement-surface"
      tabindex="-1"
      :aria-label="`在第 ${pageNumber} 页选取章位角点`"
      @click="selectCorner"
      @keydown.esc.stop.prevent="overlay.onCancelPicking"
    ></button>
  </template>
</template>

<style scoped>
.marker-layer {
  position: absolute;
  inset: 0;
  overflow: hidden;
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
  color: #d97706;
  border: 2px solid #d97706;
  background: rgb(245 158 11 / 20%);
}
.stream-highlight-image {
  color: #0891b2;
  border: 2px solid #0891b2;
  background: rgb(6 182 212 / 16%);
}
.stream-highlight-line {
  color: #7c3aed;
  border: 2px solid #7c3aed;
  background: rgb(124 58 237 / 18%);
}
.signature-placement {
  border: 2px solid #a32222;
  background: rgb(163 34 34 / 14%);
}
.stream-cross {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  overflow: visible;
}
.stream-cross line {
  stroke: currentColor;
  stroke-width: 1;
  stroke-dasharray: 5 4;
  opacity: 0.75;
}
.guide-readout {
  position: absolute;
  padding: 2px 8px;
  border-radius: 9999px;
  font-size: 11px;
  line-height: 1.4;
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
.probe-crosshair {
  position: absolute;
  inset: 0;
  pointer-events: none;
}
.probe-cross-h,
.probe-cross-v {
  position: absolute;
  background: rgb(225 29 72 / 70%);
}
.probe-cross-h {
  left: 0;
  right: 0;
  height: 1px;
}
.probe-cross-v {
  top: 0;
  bottom: 0;
  width: 1px;
}
.probe-cross-dot {
  position: absolute;
  width: 7px;
  height: 7px;
  border: 1.5px solid #e11d48;
  border-radius: 9999px;
  background: #ffffff;
  transform: translate(-50%, -50%);
}
.probe-box {
  position: absolute;
  pointer-events: none;
}
.probe-diagonals {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  overflow: visible;
}
.probe-diagonals line {
  stroke: #e11d48;
  stroke-width: 1;
  stroke-dasharray: 5 4;
  opacity: 0.85;
}
.xray-layer {
  position: absolute;
  inset: 0;
  overflow: hidden;
  pointer-events: none;
}
.xray-box,
.xray-text-run,
.xray-field,
.xray-hotspot {
  position: absolute;
  pointer-events: none;
}
.xray-box-media {
  border: 1.5px dashed #7c3aed;
}
.xray-box-crop {
  border: 1.5px solid #0284c7;
}
.xray-box-trim {
  border: 1.5px solid #16a34a;
}
.xray-box-bleed {
  border: 1.5px dashed #ea580c;
}
.xray-box-art {
  border: 1.5px dotted #0891b2;
}
.xray-tag {
  position: absolute;
  left: 4px;
  padding: 1px 6px;
  border-radius: 9999px;
  font-size: 10px;
  line-height: 1.3;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  background: rgb(29 29 31 / 88%);
  color: #ffffff;
  white-space: nowrap;
}
.xray-text-run {
  border: 1px solid rgb(217 119 6 / 72%);
  background: rgb(245 158 11 / 8%);
  border-radius: 2px;
}
.xray-field {
  border: 1.5px solid rgb(0 102 204 / 85%);
  background: rgb(0 102 204 / 8%);
  border-radius: 3px;
}
.xray-field-label {
  position: absolute;
  left: 0;
  top: -16px;
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  padding: 0 5px;
  border-radius: 5px;
  font-size: 10px;
  line-height: 1.4;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  background: rgb(29 29 31 / 88%);
  color: #ffffff;
}
.xray-hotspot-sig {
  border: 2px solid rgb(225 29 72 / 85%);
  background: rgb(225 29 72 / 10%);
  border-radius: 4px;
}
.xray-hotspot-annot {
  border: 1.5px dashed rgb(147 51 234 / 82%);
  background: rgb(147 51 234 / 8%);
  border-radius: 4px;
}
.xray-hotspot-label {
  position: absolute;
  left: 2px;
  top: 2px;
  max-width: calc(100% - 4px);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  padding: 1px 5px;
  border-radius: 5px;
  font-size: 10px;
  line-height: 1.3;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  background: rgb(29 29 31 / 88%);
  color: #ffffff;
}
</style>
