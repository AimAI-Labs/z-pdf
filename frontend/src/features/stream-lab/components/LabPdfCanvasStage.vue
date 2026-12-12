<script setup lang="ts">
import { computed, ref, useTemplateRef, watch } from "vue";
import { LAB_PAGE_HEIGHT, LAB_PAGE_WIDTH } from "../engine/contentStreamInterpreter";

export interface CanvasGuidePoint {
  x: number;
  y: number;
  svgX: number;
  svgY: number;
  pinned: boolean;
}

export interface CanvasAnchorPoint {
  x: number;
  y: number;
  label?: string;
}

const props = withDefaults(
  defineProps<{
    pageWidth?: number;
    pageHeight?: number;
    maxWidthClass?: string;
    maxWidthPx?: number;
    showRulers?: boolean;
    showCrosshair?: boolean;
    stageLabel: string;
    anchorPoint?: CanvasAnchorPoint | null;
    formatReadout?: (pt: { x: number; y: number; svgX: number; svgY: number }) => string;
  }>(),
  {
    pageWidth: LAB_PAGE_WIDTH,
    pageHeight: LAB_PAGE_HEIGHT,
    maxWidthClass: "max-w-[560px]",
    maxWidthPx: 560,
    showRulers: true,
    showCrosshair: true,
    anchorPoint: null,
    formatReadout: undefined,
  },
);

const emit = defineEmits<{
  "pointer-point": [point: CanvasGuidePoint | null];
}>();

const paperRef = useTemplateRef<HTMLDivElement>("paperRef");
const hoverPoint = ref<{ x: number; y: number; svgX: number; svgY: number } | null>(null);
const pinnedPoint = ref<{ x: number; y: number; svgX: number; svgY: number } | null>(null);

const activePoint = computed<CanvasGuidePoint | null>(() => {
  if (!props.showCrosshair) return null;
  if (hoverPoint.value) {
    return { ...hoverPoint.value, pinned: false };
  }
  if (pinnedPoint.value) {
    return { ...pinnedPoint.value, pinned: true };
  }
  return null;
});

watch(activePoint, (next) => {
  emit("pointer-point", next);
});

watch(
  () => props.showCrosshair,
  (enabled) => {
    if (!enabled) {
      hoverPoint.value = null;
      pinnedPoint.value = null;
    }
  },
);

function clearPinned() {
  pinnedPoint.value = null;
}

function clamp(val: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, val));
}

function extractPoint(
  event: MouseEvent,
): { x: number; y: number; svgX: number; svgY: number } | null {
  const el = paperRef.value;
  if (!el) return null;
  const rect = el.getBoundingClientRect();
  if (rect.width <= 0 || rect.height <= 0) return null;
  const svgX = clamp(
    ((event.clientX - rect.left) / rect.width) * props.pageWidth,
    0,
    props.pageWidth,
  );
  const svgY = clamp(
    ((event.clientY - rect.top) / rect.height) * props.pageHeight,
    0,
    props.pageHeight,
  );
  const x = Math.round(svgX * 10) / 10;
  const y = Math.round((props.pageHeight - svgY) * 10) / 10;
  return { x, y, svgX, svgY };
}

function handlePointerMove(event: PointerEvent) {
  if (!props.showCrosshair) return;
  const pt = extractPoint(event);
  if (pt) {
    hoverPoint.value = pt;
  }
}

function handlePointerLeave() {
  hoverPoint.value = null;
}

function handlePaperClick(event: MouseEvent) {
  if (!props.showCrosshair) return;
  const pt = extractPoint(event);
  if (!pt) return;
  if (pinnedPoint.value) {
    const dist = Math.hypot(pt.x - pinnedPoint.value.x, pt.y - pinnedPoint.value.y);
    if (dist <= 6) {
      pinnedPoint.value = null;
      return;
    }
  }
  pinnedPoint.value = pt;
}

const xTicks = computed(() => {
  const list: Array<{ value: number; major: boolean; percent: number }> = [];
  for (let val = 0; val <= props.pageWidth; val += 20) {
    list.push({
      value: val,
      major: val % 60 === 0,
      percent: (val / props.pageWidth) * 100,
    });
  }
  return list;
});

const yTicks = computed(() => {
  const list: Array<{ value: number; major: boolean; percent: number }> = [];
  for (let val = 0; val <= props.pageHeight; val += 20) {
    list.push({
      value: val,
      major: val % 60 === 0,
      percent: ((props.pageHeight - val) / props.pageHeight) * 100,
    });
  }
  return list;
});

const visibleAnchor = computed(() => {
  if (!props.showCrosshair || !props.anchorPoint) return null;
  const { x, y, label } = props.anchorPoint;
  if (!Number.isFinite(x) || !Number.isFinite(y)) return null;
  if (x < 0 || x > props.pageWidth || y < 0 || y > props.pageHeight) return null;
  const svgX = x;
  const svgY = props.pageHeight - y;
  return {
    x: Math.round(x * 10) / 10,
    y: Math.round(y * 10) / 10,
    leftPercent: (svgX / props.pageWidth) * 100,
    topPercent: (svgY / props.pageHeight) * 100,
    flipLeft: svgX / props.pageWidth > 0.68,
    flipTop: svgY / props.pageHeight < 0.16,
    label,
  };
});

function readoutLabel(pt: { x: number; y: number; svgX: number; svgY: number }): string {
  if (props.formatReadout) {
    return props.formatReadout(pt);
  }
  return `X ${pt.x.toFixed(1)} · Y ${pt.y.toFixed(1)} pt`;
}

function capsulePositionStyle(pt: { svgX: number; svgY: number }) {
  const leftRatio = pt.svgX / props.pageWidth;
  const topRatio = pt.svgY / props.pageHeight;
  const flipX = leftRatio > 0.62;
  const flipY = topRatio > 0.78;
  return {
    left: `${leftRatio * 100}%`,
    top: `${topRatio * 100}%`,
    transform: `translate(${flipX ? "calc(-100% - 8px)" : "8px"}, ${
      flipY ? "calc(-100% - 8px)" : "8px"
    })`,
  };
}

defineExpose({ clearPinned });
</script>

<template>
  <div
    class="relative flex min-h-0 flex-1 flex-col items-center justify-center overflow-hidden rounded-md bg-background p-2.5 sm:p-3 dark:bg-[#141416]"
  >
    <div class="lab-stage-frame flex min-h-0 w-full flex-1 items-center justify-center">
      <div
        role="group"
        :aria-label="stageLabel"
        class="lab-stage-grid grid"
        :data-rulers="showRulers ? 'true' : 'false'"
        :class="[
          maxWidthClass,
          showRulers ? 'grid-cols-[34px_1fr] grid-rows-[1fr_24px]' : 'grid-cols-1',
        ]"
        :style="{
          '--lab-page-w': String(pageWidth),
          '--lab-page-h': String(pageHeight),
          '--lab-max-w': `${maxWidthPx}px`,
        }"
      >
        <!-- 左侧 Y 轴标尺（自下而上 0 -> pageHeight） -->
        <div
          v-if="showRulers"
          aria-hidden="true"
          class="relative select-none border-r border-foreground/15"
        >
          <div
            v-for="tick in yTicks"
            :key="`yt-${tick.value}`"
            class="absolute right-0 flex items-center"
            :style="{ top: `${tick.percent}%` }"
          >
            <span
              v-if="tick.major"
              class="mr-1.5 font-mono text-[9px] leading-none tabular-nums text-muted-foreground"
              :class="
                tick.value === 0
                  ? '-translate-y-1.5'
                  : tick.value >= pageHeight
                    ? 'translate-y-1'
                    : '-translate-y-1/2'
              "
            >
              {{ tick.value }}
            </span>
            <span
              class="h-px bg-foreground/25"
              :class="tick.major ? 'w-2.5' : 'w-1.5 bg-foreground/15'"
            />
          </div>

          <!-- 语义锚点在 Y 标尺上的轻量标记 -->
          <span
            v-if="visibleAnchor && !activePoint"
            class="absolute right-0 h-px w-3 bg-foreground/60"
            :style="{ top: `${visibleAnchor.topPercent}%` }"
          />

          <!-- 实时指针 / 钉住游标 -->
          <div
            v-if="activePoint"
            class="pointer-events-none absolute right-0 z-10 flex items-center"
            :style="{ top: `${(activePoint.svgY / pageHeight) * 100}%` }"
          >
            <span
              class="mr-0.5 -translate-y-1/2 rounded-xs bg-primary px-1 py-px font-mono text-[9px] leading-tight font-semibold tabular-nums text-primary-foreground"
            >
              {{ Math.round(activePoint.y) }}
            </span>
            <span class="h-[1.5px] w-2.5 bg-primary" />
          </div>
        </div>

        <!-- 核心 PDF 白纸画布 -->
        <div
          ref="paperRef"
          class="apple-product-shadow relative w-full overflow-hidden rounded-[2px] bg-white"
          :class="showCrosshair ? 'cursor-crosshair' : ''"
          @pointermove="handlePointerMove"
          @pointerleave="handlePointerLeave"
          @click="handlePaperClick"
        >
          <slot />

          <!-- 语义锚点虚线投影（当前画笔落点或 CTM 原点） -->
          <template v-if="visibleAnchor">
            <span
              aria-hidden="true"
              class="pointer-events-none absolute inset-x-0 border-t border-dashed border-foreground/25"
              :style="{ top: `${visibleAnchor.topPercent}%` }"
            />
            <span
              aria-hidden="true"
              class="pointer-events-none absolute inset-y-0 border-l border-dashed border-foreground/25"
              :style="{ left: `${visibleAnchor.leftPercent}%` }"
            />
            <span
              aria-hidden="true"
              class="pointer-events-none absolute size-2 -translate-x-1/2 -translate-y-1/2 rounded-full border border-[#1d1d1f] bg-white"
              :style="{
                left: `${visibleAnchor.leftPercent}%`,
                top: `${visibleAnchor.topPercent}%`,
              }"
            />
            <span
              v-if="!hoverPoint"
              aria-hidden="true"
              class="pointer-events-none absolute rounded-full bg-[#1d1d1f]/80 px-2 py-0.5 font-mono text-[10px] leading-tight whitespace-nowrap tabular-nums text-white"
              :style="{
                left: `${visibleAnchor.leftPercent}%`,
                top: `${visibleAnchor.topPercent}%`,
                transform: `translate(${visibleAnchor.flipLeft ? 'calc(-100% - 6px)' : '6px'}, ${
                  visibleAnchor.flipTop ? '6px' : 'calc(-100% - 6px)'
                })`,
              }"
            >
              {{ visibleAnchor.label ? `${visibleAnchor.label} ` : "" }}({{ visibleAnchor.x }},
              {{ visibleAnchor.y }})
            </span>
          </template>

          <!-- 钉住参考十字线（虚线 Action Blue） -->
          <template v-if="showCrosshair && pinnedPoint">
            <span
              aria-hidden="true"
              class="pointer-events-none absolute inset-x-0 border-t border-dashed border-primary/70"
              :style="{ top: `${(pinnedPoint.svgY / pageHeight) * 100}%` }"
            />
            <span
              aria-hidden="true"
              class="pointer-events-none absolute inset-y-0 border-l border-dashed border-primary/70"
              :style="{ left: `${(pinnedPoint.svgX / pageWidth) * 100}%` }"
            />
            <span
              aria-hidden="true"
              class="pointer-events-none absolute size-2.5 -translate-x-1/2 -translate-y-1/2 rounded-full border-2 border-primary bg-white"
              :style="{
                left: `${(pinnedPoint.svgX / pageWidth) * 100}%`,
                top: `${(pinnedPoint.svgY / pageHeight) * 100}%`,
              }"
            />
            <span
              v-if="!hoverPoint"
              aria-hidden="true"
              class="pointer-events-none absolute z-20 rounded-full bg-[#1d1d1f]/90 px-2.5 py-0.5 font-mono text-[11px] leading-[1.4] whitespace-nowrap tabular-nums text-white"
              :style="capsulePositionStyle(pinnedPoint)"
            >
              已钉住 · {{ readoutLabel(pinnedPoint) }}
            </span>
          </template>

          <!-- 实时悬停十字线（1px 实线 Action Blue） -->
          <template v-if="showCrosshair && hoverPoint">
            <span
              aria-hidden="true"
              class="pointer-events-none absolute inset-x-0 h-px bg-primary/70"
              :style="{ top: `${(hoverPoint.svgY / pageHeight) * 100}%` }"
            />
            <span
              aria-hidden="true"
              class="pointer-events-none absolute inset-y-0 w-px bg-primary/70"
              :style="{ left: `${(hoverPoint.svgX / pageWidth) * 100}%` }"
            />
            <span
              aria-hidden="true"
              class="pointer-events-none absolute size-2 -translate-x-1/2 -translate-y-1/2 rounded-full border border-primary bg-white"
              :style="{
                left: `${(hoverPoint.svgX / pageWidth) * 100}%`,
                top: `${(hoverPoint.svgY / pageHeight) * 100}%`,
              }"
            />
            <span
              aria-hidden="true"
              class="pointer-events-none absolute z-20 rounded-full bg-[#1d1d1f]/90 px-2.5 py-0.5 font-mono text-[11px] leading-[1.4] whitespace-nowrap tabular-nums text-white"
              :style="capsulePositionStyle(hoverPoint)"
            >
              {{ readoutLabel(hoverPoint) }}
            </span>
          </template>
        </div>

        <!-- 左下角单位角标 -->
        <div
          v-if="showRulers"
          aria-hidden="true"
          class="flex items-start justify-end pr-1.5 pt-1 font-mono text-[10px] leading-none text-muted-foreground"
        >
          pt
        </div>

        <!-- 底部 X 轴标尺（自左向右 0 -> pageWidth） -->
        <div
          v-if="showRulers"
          aria-hidden="true"
          class="relative select-none border-t border-foreground/15"
        >
          <div
            v-for="tick in xTicks"
            :key="`xt-${tick.value}`"
            class="absolute top-0 flex flex-col items-center"
            :style="{ left: `${tick.percent}%` }"
          >
            <span
              class="w-px bg-foreground/25"
              :class="tick.major ? 'h-2.5' : 'h-1.5 bg-foreground/15'"
            />
            <span
              v-if="tick.major"
              class="mt-0.5 font-mono text-[9px] leading-none tabular-nums text-muted-foreground"
              :class="
                tick.value === 0
                  ? 'translate-x-1'
                  : tick.value >= pageWidth
                    ? '-translate-x-full'
                    : '-translate-x-1/2'
              "
            >
              {{ tick.value }}
            </span>
          </div>

          <!-- 语义锚点在 X 标尺上的轻量标记 -->
          <span
            v-if="visibleAnchor && !activePoint"
            class="absolute top-0 h-3 w-px bg-foreground/60"
            :style="{ left: `${visibleAnchor.leftPercent}%` }"
          />

          <!-- 实时指针 / 钉住游标 -->
          <div
            v-if="activePoint"
            class="pointer-events-none absolute top-0 z-10 flex flex-col items-center"
            :style="{ left: `${(activePoint.svgX / pageWidth) * 100}%` }"
          >
            <span class="h-2.5 w-[1.5px] bg-primary" />
            <span
              class="-translate-x-1/2 rounded-xs bg-primary px-1 py-px font-mono text-[9px] leading-tight font-semibold tabular-nums text-primary-foreground"
            >
              {{ Math.round(activePoint.x) }}
            </span>
          </div>
        </div>
      </div>
    </div>

    <div
      v-if="showCrosshair && pinnedPoint"
      class="apple-overlay-shadow absolute right-2.5 bottom-2 z-20 flex items-center gap-2.5 rounded-full border border-foreground/[0.08] bg-card/90 px-2.5 py-0.5 text-[11px] text-muted-foreground backdrop-blur-sm"
    >
      <span class="font-mono tabular-nums text-foreground">
        已钉住 ({{ pinnedPoint.x }}, {{ pinnedPoint.y }}) pt
      </span>
      <button
        type="button"
        class="font-semibold text-primary hover:underline focus-visible:outline-2 focus-visible:outline-ring"
        @click="clearPinned"
      >
        取消钉住
      </button>
    </div>
  </div>
</template>

<style scoped>
.lab-stage-grid {
  width: min(100%, var(--lab-max-w, 560px));
}

@media (min-width: 1024px) {
  .lab-stage-frame {
    container-type: size;
  }

  .lab-stage-grid[data-rulers="true"] {
    width: min(
      100cqw,
      calc((100cqh - 24px) * (var(--lab-page-w) / var(--lab-page-h)) + 34px),
      calc(var(--lab-max-w, 560px) + 34px)
    );
  }

  .lab-stage-grid[data-rulers="false"] {
    width: min(
      100cqw,
      calc(100cqh * (var(--lab-page-w) / var(--lab-page-h))),
      var(--lab-max-w, 560px)
    );
  }
}
</style>
