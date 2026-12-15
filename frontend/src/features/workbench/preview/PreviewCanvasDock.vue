<script setup lang="ts">
import {
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Crosshair,
  Minus,
  MoveDiagonal2,
  Pin,
  Plus,
  Ruler,
  ScanEye,
} from "@lucide/vue";
import { SliderRange, SliderRoot, SliderThumb, SliderTrack } from "reka-ui";
import { computed, onBeforeUnmount, onMounted, useTemplateRef } from "vue";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import type { XRayOptions } from "../api";
import {
  MAX_ZOOM,
  MIN_ZOOM,
  ZOOM_PRESETS,
  clampZoom,
  formatZoomLabel,
  sliderPositionToZoom,
  stepZoom,
  zoomToSliderPosition,
} from "../previewZoom";

const props = defineProps<{
  pageNumber: number;
  pageCount: number;
  showGuides: boolean;
  pinGuidesEnabled: boolean;
  probeCrosshair: boolean;
  probeDiagonal: boolean;
  xray: XRayOptions;
  streamLoading?: boolean;
  zoom: number;
  placementEnabled?: boolean;
  placementPicking?: boolean;
  placementSelected?: boolean;
  placementPanelOpen?: boolean;
}>();

const emit = defineEmits<{
  "jump-page": [page: number];
  "toggle-guides": [];
  "toggle-pin": [];
  "update:probe-crosshair": [enabled: boolean];
  "update:probe-diagonal": [enabled: boolean];
  "update:xray": [xray: XRayOptions];
  "update:zoom": [zoom: number];
  "toggle-picking": [];
  "toggle-placement-panel": [];
  height: [height: number];
}>();

const dockElement = useTemplateRef<HTMLDivElement>("dockElement");
const placementTrigger = useTemplateRef<HTMLButtonElement>("placementTrigger");
let dockObserver: ResizeObserver | undefined;

function reportDockHeight() {
  emit("height", dockElement.value?.offsetHeight ?? 0);
}

function focusPlacementTrigger() {
  placementTrigger.value?.focus();
}

onMounted(() => {
  if (typeof ResizeObserver === "undefined" || !dockElement.value) {
    reportDockHeight();
    return;
  }
  dockObserver = new ResizeObserver(reportDockHeight);
  dockObserver.observe(dockElement.value);
  reportDockHeight();
});

onBeforeUnmount(() => {
  dockObserver?.disconnect();
  dockObserver = undefined;
});

defineExpose({ focusPlacementTrigger });

function commitPageInput(input: HTMLInputElement) {
  const value = input.valueAsNumber;
  if (Number.isInteger(value) && value >= 1 && value <= props.pageCount) {
    emit("jump-page", value);
  } else {
    input.value = String(props.pageNumber);
  }
}

function updateZoom(value: unknown) {
  const parsed = Number(value);
  if (Number.isFinite(parsed) && parsed > 0) {
    emit("update:zoom", clampZoom(parsed));
  }
}

function updateSliderZoom(value: unknown) {
  const parsed = Number(value);
  if (Number.isFinite(parsed)) {
    emit("update:zoom", sliderPositionToZoom(parsed));
  }
}

const activeXrayCount = computed(() => {
  let count = 0;
  if (props.xray.boxes) count += 1;
  if (props.xray.fields) count += 1;
  if (props.xray.textRuns) count += 1;
  if (props.xray.hotspots) count += 1;
  return count;
});

function toggleXrayKey(key: keyof XRayOptions) {
  emit("update:xray", { ...props.xray, [key]: !props.xray[key] });
}

function setAllXray(enabled: boolean) {
  emit("update:xray", {
    boxes: enabled,
    fields: enabled,
    textRuns: enabled,
    hotspots: enabled,
  });
}

const XRAY_ITEMS: ReadonlyArray<{
  key: keyof XRayOptions;
  label: string;
  hint: string;
  swatchClass: string;
}> = [
  {
    key: "boxes",
    label: "Page Boxes",
    hint: "MediaBox / CropBox / TrimBox / BleedBox",
    swatchClass: "bg-sky-500",
  },
  {
    key: "fields",
    label: "AcroForm 字段与名称",
    hint: "显示控件边界框、字段全名与类型",
    swatchClass: "bg-blue-600",
  },
  {
    key: "textRuns",
    label: "文本断词切片边界",
    hint: "透视 Content Stream 中逐段文本渲染块；双击查看控件或文本切片，重叠控件连续双击可切换下一层",
    swatchClass: "bg-amber-500",
  },
  {
    key: "hotspots",
    label: "签章 / 批注热区",
    hint: "标记签章域、Annotation 与 Widget 区域",
    swatchClass: "bg-rose-600",
  },
];
</script>

<template>
  <div
    class="canvas-dock-wrap pointer-events-none absolute inset-x-4 bottom-4 z-20 flex justify-end max-[961px]:static max-[961px]:shrink-0 max-[961px]:justify-center max-[961px]:p-2"
  >
    <div
      ref="dockElement"
      role="toolbar"
      aria-label="PDF 画布控制栏"
      class="canvas-dock apple-frosted-white apple-overlay-shadow pointer-events-auto inline-flex max-w-full flex-wrap items-center justify-end gap-1 rounded-[14px] border border-foreground/[0.08] p-1.5"
    >
      <div class="dock-pages flex items-center gap-0.5">
        <button
          type="button"
          aria-label="上一页"
          title="上一页"
          :disabled="pageNumber <= 1 || pageCount <= 0"
          class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
          @click="emit('jump-page', pageNumber - 1)"
        >
          <ChevronLeft class="size-3.5" />
        </button>
        <label
          class="flex items-center gap-1 px-0.5 text-[12px] tabular-nums text-muted-foreground"
        >
          <span class="sr-only">页码</span>
          <input
            type="number"
            min="1"
            :max="Math.max(1, pageCount)"
            :value="pageNumber"
            :disabled="pageCount <= 0"
            class="dock-page-input h-7 w-11 rounded-[6px] border border-foreground/[0.08] bg-card/90 px-1.5 text-center text-[12px] tabular-nums text-foreground transition-[border-color] duration-150 focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring disabled:opacity-45"
            @change="commitPageInput($event.target as HTMLInputElement)"
            @keydown.enter.prevent="commitPageInput($event.target as HTMLInputElement)"
          />
          <span aria-hidden="true">/ {{ pageCount > 0 ? pageCount : "—" }}</span>
        </label>
        <button
          type="button"
          aria-label="下一页"
          title="下一页"
          :disabled="pageCount <= 0 || pageNumber >= pageCount"
          class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
          @click="emit('jump-page', pageNumber + 1)"
        >
          <ChevronRight class="size-3.5" />
        </button>
      </div>

      <span class="mx-0.5 h-4 w-px shrink-0 bg-foreground/[0.08]" aria-hidden="true"></span>

      <div class="dock-guides flex items-center gap-1">
        <button
          type="button"
          :aria-pressed="showGuides"
          aria-label="坐标线"
          title="显示/隐藏坐标线"
          class="inline-flex h-7 items-center gap-1 rounded-[8px] px-2 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring active:scale-[0.96] motion-reduce:active:scale-100"
          :class="
            showGuides
              ? 'bg-primary text-primary-foreground hover:bg-primary-focus'
              : 'text-foreground hover:bg-foreground/[0.05]'
          "
          @click="emit('toggle-guides')"
        >
          <Ruler class="size-3.5 shrink-0" />
          <span class="dock-label">坐标线</span>
        </button>
        <button
          type="button"
          :aria-pressed="pinGuidesEnabled"
          :disabled="!showGuides"
          aria-label="固定坐标线"
          title="在 PDF 页面轻触或右击固定坐标线，再次操作可解除"
          class="inline-flex h-7 items-center gap-1 rounded-[8px] px-2 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.96] motion-reduce:active:scale-100"
          :class="
            pinGuidesEnabled
              ? 'bg-primary text-primary-foreground hover:bg-primary-focus'
              : 'text-foreground hover:bg-foreground/[0.05]'
          "
          @click="emit('toggle-pin')"
        >
          <Pin class="size-3.5 shrink-0" />
          <span class="dock-label">固定坐标</span>
        </button>

        <Popover>
          <PopoverTrigger as-child>
            <button
              type="button"
              :aria-pressed="activeXrayCount > 0"
              aria-label="X-Ray 视觉透视"
              title="切换页面边界、字段名、断词切片与签章热区叠加层"
              class="inline-flex h-7 items-center gap-1 rounded-[8px] px-2 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring active:scale-[0.96] motion-reduce:active:scale-100"
              :class="
                activeXrayCount > 0
                  ? 'bg-primary text-primary-foreground hover:bg-primary-focus'
                  : 'text-foreground hover:bg-foreground/[0.05]'
              "
            >
              <ScanEye class="size-3.5 shrink-0" />
              <span class="dock-label">X-Ray</span>
              <span
                v-if="activeXrayCount > 0"
                class="inline-flex min-w-4 items-center justify-center rounded-full bg-primary-foreground/20 px-1 text-[10px] font-semibold tabular-nums"
              >
                {{ activeXrayCount }}
              </span>
            </button>
          </PopoverTrigger>
          <PopoverContent side="top" align="center" class="w-72 p-3">
            <div class="mb-2 flex items-center justify-between gap-2 px-1">
              <span class="text-[12px] font-semibold tracking-[-0.012em] text-foreground">
                X-Ray 视觉诊断叠加层
              </span>
              <button
                type="button"
                class="rounded-[6px] px-1.5 py-0.5 text-[11px] font-semibold text-primary transition-[color,background-color,transform] duration-150 ease-out hover:bg-primary/10 active:scale-[0.96] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
                @click="setAllXray(activeXrayCount < XRAY_ITEMS.length)"
              >
                {{ activeXrayCount < XRAY_ITEMS.length ? "全部开启" : "全部关闭" }}
              </button>
            </div>
            <div class="grid gap-1">
              <label
                v-for="item in XRAY_ITEMS"
                :key="item.key"
                class="flex cursor-pointer items-start gap-2.5 rounded-[9px] border border-transparent px-2 py-1.5 transition-[color,background-color,border-color] duration-150 hover:border-foreground/[0.08] hover:bg-foreground/[0.04]"
              >
                <input
                  type="checkbox"
                  :checked="xray[item.key]"
                  class="mt-0.5 size-3.5 shrink-0 rounded-[4px] border-input accent-primary"
                  @change="toggleXrayKey(item.key)"
                />
                <span class="min-w-0 flex-1">
                  <span
                    class="flex items-center gap-1.5 text-[12px] font-semibold tracking-[-0.01em] text-foreground"
                  >
                    <span class="size-2 shrink-0 rounded-full" :class="item.swatchClass" />
                    {{ item.label }}
                  </span>
                  <span class="mt-0.5 block text-[11px] leading-snug text-muted-foreground">
                    {{ item.hint }}
                  </span>
                </span>
              </label>
            </div>
            <p
              v-if="streamLoading && (xray.textRuns || xray.hotspots)"
              class="mt-2 px-1 text-[11px] text-muted-foreground"
              role="status"
            >
              正在提取页面数据流用于切片与热区透视…
            </p>
          </PopoverContent>
        </Popover>
        <template v-if="xray.textRuns">
          <button
            type="button"
            :aria-pressed="probeCrosshair"
            aria-label="控件十字定位线"
            title="显示/隐藏控件中心十字定位线"
            class="inline-flex h-7 items-center gap-1 rounded-[8px] px-2 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring active:scale-[0.96] motion-reduce:active:scale-100"
            :class="
              probeCrosshair
                ? 'bg-primary text-primary-foreground hover:bg-primary-focus'
                : 'text-foreground hover:bg-foreground/[0.05]'
            "
            @click="emit('update:probe-crosshair', !probeCrosshair)"
          >
            <Crosshair class="size-3.5 shrink-0" />
            <span class="dock-label">十字线</span>
          </button>
          <button
            type="button"
            :aria-pressed="probeDiagonal"
            aria-label="控件对角虚线"
            title="显示/隐藏控件对角虚线定位线"
            class="inline-flex h-7 items-center gap-1 rounded-[8px] px-2 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring active:scale-[0.96] motion-reduce:active:scale-100"
            :class="
              probeDiagonal
                ? 'bg-primary text-primary-foreground hover:bg-primary-focus'
                : 'text-foreground hover:bg-foreground/[0.05]'
            "
            @click="emit('update:probe-diagonal', !probeDiagonal)"
          >
            <MoveDiagonal2 class="size-3.5 shrink-0" />
            <span class="dock-label">对角虚线</span>
          </button>
        </template>
      </div>

      <template v-if="placementEnabled">
        <span class="mx-0.5 h-4 w-px shrink-0 bg-foreground/[0.08]" aria-hidden="true"></span>

        <div class="dock-placement flex items-center">
          <button
            ref="placementTrigger"
            type="button"
            data-placement-trigger
            :aria-pressed="placementPicking"
            aria-label="章位"
            :title="placementPicking ? '取消章位框选（Esc）' : '在画布框选章位'"
            class="inline-flex h-7 items-center gap-1 rounded-[8px] px-2 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring active:scale-[0.96] motion-reduce:active:scale-100"
            :class="
              placementPicking
                ? 'bg-primary text-primary-foreground hover:bg-primary-focus'
                : 'text-foreground hover:bg-foreground/[0.05]'
            "
            @click="emit('toggle-picking')"
          >
            <Crosshair class="size-3.5 shrink-0" />
            <span class="dock-label">{{ placementPicking ? "取消框选" : "章位" }}</span>
            <span
              v-if="placementSelected && !placementPicking"
              class="size-1.5 shrink-0 rounded-full bg-primary"
              aria-hidden="true"
            ></span>
          </button>
          <button
            type="button"
            data-placement-trigger
            :aria-expanded="placementPanelOpen"
            aria-haspopup="dialog"
            aria-label="章位坐标面板"
            title="章位坐标与状态"
            class="inline-flex size-6 items-center justify-center rounded-[8px] text-muted-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring active:scale-[0.95] motion-reduce:active:scale-100"
            :class="{ 'bg-foreground/[0.06] text-foreground': placementPanelOpen }"
            @click="emit('toggle-placement-panel')"
          >
            <ChevronDown
              class="size-3.5 transition-transform duration-150"
              :class="{ 'rotate-180': placementPanelOpen }"
            />
          </button>
        </div>
      </template>

      <span class="mx-0.5 h-4 w-px shrink-0 bg-foreground/[0.08]" aria-hidden="true"></span>

      <div class="dock-zoom flex items-center gap-0.5">
        <button
          type="button"
          aria-label="缩小"
          title="缩小"
          :disabled="zoom <= MIN_ZOOM"
          class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
          @click="emit('update:zoom', stepZoom(zoom, -1))"
        >
          <Minus class="size-3.5" />
        </button>
        <SliderRoot
          :model-value="[zoomToSliderPosition(zoom)]"
          :min="0"
          :max="100"
          :step="0.1"
          class="dock-slider relative mx-1 flex h-7 w-20 touch-none items-center select-none"
          @update:model-value="updateSliderZoom($event?.[0])"
        >
          <SliderTrack class="relative h-1 w-full overflow-hidden rounded-full bg-muted">
            <SliderRange class="absolute h-full rounded-full bg-primary" />
          </SliderTrack>
          <SliderThumb
            aria-label="微调缩放比例"
            :aria-valuetext="formatZoomLabel(zoom)"
            class="block size-3.5 rounded-full border border-primary bg-card focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
          />
        </SliderRoot>
        <Select :model-value="String(zoom)" @update:model-value="updateZoom">
          <SelectTrigger
            class="min-h-7 h-7 w-[92px] border-transparent bg-transparent px-2 py-0.5 text-[12px] tabular-nums hover:border-transparent hover:bg-foreground/[0.05]"
            aria-label="缩放比例"
          >
            <SelectValue>{{ formatZoomLabel(zoom) }}</SelectValue>
          </SelectTrigger>
          <SelectContent side="top" align="end">
            <SelectItem v-for="preset in ZOOM_PRESETS" :key="preset" :value="String(preset)">
              {{ formatZoomLabel(preset) }}
            </SelectItem>
          </SelectContent>
        </Select>
        <button
          type="button"
          aria-label="放大"
          title="放大"
          :disabled="zoom >= MAX_ZOOM"
          class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
          @click="emit('update:zoom', stepZoom(zoom, 1))"
        >
          <Plus class="size-3.5" />
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.dock-page-input {
  -moz-appearance: textfield;
}
.dock-page-input::-webkit-inner-spin-button,
.dock-page-input::-webkit-outer-spin-button {
  -webkit-appearance: none;
  margin: 0;
}
@container (max-width: 720px) {
  .dock-label {
    display: none;
  }
}
@media (width < 961px) {
  .canvas-dock {
    justify-content: center;
    gap: 0;
    padding: 0.25rem;
  }
  .canvas-dock :deep(button),
  .dock-page-input {
    min-width: 2.5rem;
    min-height: 2.5rem;
    justify-content: center;
  }
  .dock-page-input {
    font-size: 1rem;
  }
  @container (max-width: 640px) {
    .canvas-dock {
      display: grid;
      width: 100%;
      max-width: 26rem;
      grid-template-columns: auto 1fr auto;
      justify-items: center;
    }
    .dock-pages {
      grid-column: 1 / 3;
    }
    .dock-guides {
      gap: 0.125rem;
    }
    .dock-guides button {
      padding-inline: 0.25rem;
    }
    .dock-placement .dock-label {
      display: inline;
    }
    .canvas-dock > span,
    .dock-placement ~ .dock-zoom .dock-slider {
      display: none;
    }
    .dock-zoom {
      grid-column: 1 / -1;
      justify-content: center;
    }
    .dock-placement ~ .dock-zoom {
      grid-column: 2 / -1;
    }
  }
  @container (max-width: 360px) {
    .dock-pages button,
    .dock-guides button {
      min-width: 2.25rem;
    }
    .dock-pages label {
      padding-inline: 0;
      white-space: nowrap;
    }
    .dock-placement button {
      padding-inline: 0.25rem;
    }
    .dock-placement .dock-label {
      font-size: 0.6875rem;
    }
  }
}
</style>
