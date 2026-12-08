<script setup lang="ts">
import {
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Crosshair,
  Minus,
  Pin,
  Plus,
  Ruler,
} from "@lucide/vue";
import { SliderRange, SliderRoot, SliderThumb, SliderTrack } from "reka-ui";
import { onBeforeUnmount, onMounted, useTemplateRef } from "vue";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { MAX_ZOOM, MIN_ZOOM, clampZoom, formatZoomLabel, stepZoom } from "../previewZoom";

const props = defineProps<{
  pageNumber: number;
  pageCount: number;
  showGuides: boolean;
  pinGuidesEnabled: boolean;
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
</script>

<template>
  <div
    class="canvas-dock-wrap pointer-events-none absolute inset-x-4 bottom-4 z-20 flex justify-end"
  >
    <div
      ref="dockElement"
      role="toolbar"
      aria-label="PDF 画布控制栏"
      class="canvas-dock apple-frosted-white apple-overlay-shadow pointer-events-auto inline-flex max-w-full flex-wrap items-center justify-end gap-1 rounded-[14px] border border-foreground/[0.08] p-1.5"
    >
      <div class="flex items-center gap-0.5">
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

      <div class="flex items-center gap-1">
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
          aria-label="右击固定"
          title="在 PDF 页面右击固定坐标线，再右击解除"
          class="inline-flex h-7 items-center gap-1 rounded-[8px] px-2 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.96] motion-reduce:active:scale-100"
          :class="
            pinGuidesEnabled
              ? 'bg-primary text-primary-foreground hover:bg-primary-focus'
              : 'text-foreground hover:bg-foreground/[0.05]'
          "
          @click="emit('toggle-pin')"
        >
          <Pin class="size-3.5 shrink-0" />
          <span class="dock-label">右击固定</span>
        </button>
      </div>

      <template v-if="placementEnabled">
        <span class="mx-0.5 h-4 w-px shrink-0 bg-foreground/[0.08]" aria-hidden="true"></span>

        <div class="flex items-center">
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

      <div class="flex items-center gap-0.5">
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
          :model-value="[zoom]"
          :min="MIN_ZOOM"
          :max="MAX_ZOOM"
          :step="0.01"
          class="relative mx-1 flex h-7 w-20 touch-none items-center select-none"
          @update:model-value="updateZoom($event?.[0])"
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
            <SelectItem value="0.5">50%</SelectItem>
            <SelectItem value="0.75">75%</SelectItem>
            <SelectItem value="1">适合宽度</SelectItem>
            <SelectItem value="1.25">125%</SelectItem>
            <SelectItem value="1.5">150%</SelectItem>
            <SelectItem value="2">200%</SelectItem>
            <SelectItem value="3">300%</SelectItem>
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
@container (max-width: 560px) {
  .dock-label {
    display: none;
  }
}
</style>
