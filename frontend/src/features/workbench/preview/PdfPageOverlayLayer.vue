<script setup lang="ts">
import { computed, inject, nextTick, onBeforeUnmount, ref, useTemplateRef, watch } from "vue";
import type { Viewport } from "@/lib/pdfjs";
import type { SignaturePlacement } from "../api";
import { formatSignatureRegion } from "../signatureRegion";
import { clientPointToPdf, rectangleStyle, streamEventTone, type PageMarker } from "./pdfCoords";
import { PREVIEW_OVERLAY_KEY } from "./previewContext";

const props = defineProps<{
  pageNumber: number;
  viewport?: Viewport;
  pageReady: boolean;
  renderError: string;
  markers: readonly PageMarker[];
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

const stampHovered = ref(false);
const stampLocked = ref(false);
const stampGuideVisible = computed(
  () => Boolean(stamp.value) && (stampHovered.value || stampLocked.value),
);

function hitStamp(event: MouseEvent): boolean {
  const view = props.viewport;
  const placement = props.placement;
  const paper = props.paper;
  if (!view || !placement || !paper || placement.pageIndex !== props.pageNumber - 1) return false;
  const bounds = paper.getBoundingClientRect();
  if (!bounds.width || !bounds.height) return false;
  const point = clientPointToPdf(event.clientX, event.clientY, bounds, view);
  if (!point) return false;
  const [x1 = 0, y1 = 0, x2 = 0, y2 = 0] = placement.rect;
  return (
    point.x >= Math.min(x1, x2) &&
    point.x <= Math.max(x1, x2) &&
    point.y >= Math.min(y1, y2) &&
    point.y <= Math.max(y1, y2)
  );
}

let detachStampTracking: (() => void) | undefined;

watch(
  () => props.paper,
  (paper) => {
    detachStampTracking?.();
    detachStampTracking = undefined;
    stampHovered.value = false;
    stampLocked.value = false;
    if (!paper) return;

    const onMove = (event: MouseEvent) => {
      stampHovered.value = hitStamp(event);
    };
    const onLeave = () => {
      stampHovered.value = false;
      stampLocked.value = false;
    };
    const onClick = (event: MouseEvent) => {
      if (!hitStamp(event)) return;
      stampLocked.value = !stampLocked.value;
    };

    paper.addEventListener("mousemove", onMove);
    paper.addEventListener("mouseleave", onLeave);
    paper.addEventListener("click", onClick);
    detachStampTracking = () => {
      paper.removeEventListener("mousemove", onMove);
      paper.removeEventListener("mouseleave", onLeave);
      paper.removeEventListener("click", onClick);
    };
  },
  { immediate: true },
);

watch(
  () => props.placement?.rect,
  () => {
    stampLocked.value = false;
  },
);

onBeforeUnmount(() => {
  detachStampTracking?.();
  detachStampTracking = undefined;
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
      :class="{ selected: marker.name === overlay.activeField.value }"
      :style="marker.style"
      @click="selectMarker(marker, $event)"
    ></button>
  </div>
  <template v-if="pageReady && !renderError">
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
    ></span>
    <template v-if="stamp">
      <span
        class="signature-placement"
        :class="{ active: stampGuideVisible }"
        :style="stamp.style"
        aria-hidden="true"
      >
        <svg
          v-if="stampGuideVisible"
          class="signature-cross"
          viewBox="0 0 100 100"
          preserveAspectRatio="none"
          focusable="false"
        >
          <line x1="0" y1="0" x2="100" y2="100" vector-effect="non-scaling-stroke" />
          <line x1="100" y1="0" x2="0" y2="100" vector-effect="non-scaling-stroke" />
        </svg>
      </span>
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
  transition: background-color 120ms ease-out;
}
.signature-placement.active {
  background: rgb(163 34 34 / 22%);
}
.signature-cross {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  overflow: visible;
}
.signature-cross line {
  stroke: #a32222;
  stroke-width: 1;
  stroke-dasharray: 5 4;
  opacity: 0.7;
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
</style>
