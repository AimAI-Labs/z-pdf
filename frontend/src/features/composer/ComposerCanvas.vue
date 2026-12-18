<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, toRef, useTemplateRef } from "vue";
import CanvasControlRenderer from "./components/CanvasControlRenderer.vue";
import CanvasControlToolbar from "./components/CanvasControlToolbar.vue";
import { useCanvasInteraction } from "./composables/useCanvasInteraction";
import { useCanvasKeyboard } from "./composables/useCanvasKeyboard";
import { useCanvasWheelZoom } from "./composables/useCanvasWheelZoom";
import { GRID_STEP } from "./controlFactory";
import { CONTROL_KIND_META } from "./presets";
import type { CanvasControl, ControlSize } from "./types";

const props = defineProps<{
  pageWidth: number;
  pageHeight: number;
  zoom: number | "fit";
  snapToGrid: boolean;
  items: CanvasControl[];
  dragSize: ControlSize | null;
  selectedId: string | null;
  favorited: boolean;
  backgroundUrl?: string;
  showBackground?: boolean;
  keyboardDisabled?: boolean;
}>();

const emit = defineEmits<{
  "update:zoom": [zoom: number];
  select: [instanceId: string | null];
  updateItem: [instanceId: string, patch: Partial<CanvasControl>];
  duplicateItem: [instanceId: string];
  toggleFavorite: [item: CanvasControl];
  deleteItem: [instanceId: string];
  dropLibraryItem: [payload: { kind: "saved" | "preset"; key: string; x: number; y: number }];
}>();

const sheetRef = useTemplateRef<HTMLDivElement>("sheetRef");
const stageRef = useTemplateRef<HTMLDivElement>("stageRef");
const stageWidth = ref(0);
const zoom = computed(() => {
  if (props.zoom !== "fit") return props.zoom;
  return stageWidth.value > 0 ? Math.min(1, stageWidth.value / props.pageWidth) : 1;
});

const handleWheel = useCanvasWheelZoom(stageRef, sheetRef, zoom, (next) =>
  emit("update:zoom", next),
);

const observer = new ResizeObserver(([entry]) => {
  if (entry?.contentRect.width) stageWidth.value = entry.contentRect.width;
});
onMounted(() => {
  if (stageRef.value) observer.observe(stageRef.value);
});
onBeforeUnmount(() => observer.disconnect());

const {
  placement,
  dropPreview,
  interacting,
  startMove,
  startResize,
  handlePointerMove,
  stopInteraction,
  handleDragOver,
  handleDragLeave,
  handleDrop,
} = useCanvasInteraction({
  sheetRef,
  pageWidth: toRef(props, "pageWidth"),
  pageHeight: toRef(props, "pageHeight"),
  zoom,
  snapToGrid: toRef(props, "snapToGrid"),
  items: toRef(props, "items"),
  dragSize: toRef(props, "dragSize"),
  onSelect: (id) => emit("select", id),
  onUpdateItem: (id, patch) => emit("updateItem", id, patch),
  onDropLibraryItem: (payload) => emit("dropLibraryItem", payload),
});

useCanvasKeyboard({
  selectedId: toRef(props, "selectedId"),
  items: toRef(props, "items"),
  pageWidth: toRef(props, "pageWidth"),
  pageHeight: toRef(props, "pageHeight"),
  disabled: () => Boolean(props.keyboardDisabled) || interacting.value,
  onUpdateItem: (id, patch) => emit("updateItem", id, patch),
  onDeleteItem: (id) => emit("deleteItem", id),
  onDeselect: () => emit("select", null),
});

const sheetStyle = computed(() => {
  const gridStepPx = GRID_STEP * 2 * zoom.value;
  return {
    width: `${Math.round(props.pageWidth * zoom.value)}px`,
    height: `${Math.round(props.pageHeight * zoom.value)}px`,
    backgroundSize: props.snapToGrid ? `${gridStepPx}px ${gridStepPx}px` : undefined,
  };
});

function itemStyle(item: Pick<CanvasControl, "x" | "y" | "width" | "height">) {
  return {
    left: `${item.x * zoom.value}px`,
    top: `${item.y * zoom.value}px`,
    width: `${item.width * zoom.value}px`,
    height: `${item.height * zoom.value}px`,
  };
}
</script>

<template>
  <div
    ref="stageRef"
    class="composer-stage relative min-w-0 flex-1 overflow-auto bg-background px-4 py-6 sm:p-8"
    @wheel="handleWheel"
    @click.self="emit('select', null)"
  >
    <div class="mx-auto flex w-fit flex-col items-center gap-2">
      <div
        ref="sheetRef"
        :style="sheetStyle"
        :class="[
          'relative bg-white apple-product-shadow select-none transition-shadow',
          snapToGrid ? 'canvas-grid' : '',
          dropPreview ? 'ring-2 ring-primary' : '',
        ]"
        @click.self="emit('select', null)"
        @dragover="handleDragOver"
        @dragleave="handleDragLeave"
        @drop="handleDrop"
      >
        <!-- 原 PDF 参考底图（纯内存预览，无位移动画） -->
        <img
          v-if="showBackground !== false && backgroundUrl"
          :src="backgroundUrl"
          alt="参考模板底图"
          draggable="false"
          :style="{ opacity: 0.55 }"
          class="pointer-events-none absolute inset-0 size-full select-none object-fill"
        />

        <div
          v-for="item in items"
          :key="item.instanceId"
          :style="itemStyle(item)"
          :class="[
            'group absolute cursor-move touch-none box-border',
            selectedId === item.instanceId
              ? 'z-20 ring-2 ring-primary ring-offset-1'
              : 'z-10 hover:ring-1 hover:ring-primary/50',
          ]"
          @pointerdown="startMove($event, item)"
          @pointermove="handlePointerMove"
          @pointerup="stopInteraction"
          @pointercancel="stopInteraction"
          @lostpointercapture="stopInteraction"
        >
          <CanvasControlRenderer
            :item="item"
            :zoom="zoom"
            @update="emit('updateItem', item.instanceId, $event)"
          />

          <template v-if="selectedId === item.instanceId">
            <span
              v-if="interacting"
              class="pointer-events-none absolute -top-5 left-0 rounded-[5px] bg-primary px-1.5 py-0.5 font-mono text-[10px] font-medium whitespace-nowrap text-primary-foreground"
            >
              {{ CONTROL_KIND_META[item.kind].shortLabel }} · {{ item.name }}
            </span>
            <CanvasControlToolbar
              v-else-if="stageRef && !dropPreview && !keyboardDisabled"
              :item="item"
              :stage="stageRef"
              :favorited="favorited"
              :page-width="pageWidth"
              :page-height="pageHeight"
              @update="emit('updateItem', item.instanceId, $event)"
              @duplicate="emit('duplicateItem', item.instanceId)"
              @toggle-favorite="emit('toggleFavorite', item)"
              @remove="emit('deleteItem', item.instanceId)"
            />
            <div
              class="absolute -right-1 -bottom-1 size-2.5 cursor-nwse-resize rounded-full border-[1.5px] border-card bg-primary pointer-coarse:after:absolute pointer-coarse:after:-inset-2"
              title="拖拽调整尺寸"
              @pointerdown="startResize($event, item)"
            />
          </template>
        </div>

        <div
          v-if="placement"
          aria-hidden="true"
          class="pointer-events-none absolute inset-0 z-30 overflow-hidden"
        >
          <div
            v-if="dropPreview"
            :style="itemStyle(dropPreview)"
            class="absolute border border-dashed border-sky-600 bg-sky-500/10"
          />
          <div
            v-if="placement.guideX !== undefined"
            class="absolute inset-y-0 w-px bg-fuchsia-500"
            :style="{ left: `min(${placement.guideX * zoom}px, 100% - 1px)` }"
          />
          <div
            v-if="placement.guideY !== undefined"
            class="absolute inset-x-0 h-px bg-fuchsia-500"
            :style="{ top: `min(${placement.guideY * zoom}px, 100% - 1px)` }"
          />
        </div>
      </div>

      <p
        class="apple-frosted-white rounded-[10px] border border-foreground/[0.08] px-3 py-1 text-center text-[11px] tabular-nums text-muted-foreground"
      >
        画布尺寸 {{ pageWidth }} × {{ pageHeight }} pt · 缩放 {{ Math.round(zoom * 100) }}%
        <span class="max-[1100px]:hidden">
          · Alt 拖动暂停吸附 · Ctrl + 滚轮缩放 · 方向键微调（Shift + 方向键 8pt）</span
        >
      </p>
    </div>
  </div>
</template>

<style scoped>
@font-face {
  font-family: "Zhuque Fangsong";
  src: url("/vendor/composer-fonts/ZhuqueFangsong-Regular.ttf") format("truetype");
  font-display: swap;
}

@font-face {
  font-family: "LXGW WenKai GB Lite";
  src: url("/vendor/composer-fonts/LXGWWenKaiGBLite-Regular.ttf") format("truetype");
  font-display: swap;
}

.canvas-grid {
  background-image: radial-gradient(circle, rgb(0 0 0 / 12%) 0.75px, transparent 0.75px);
}
</style>
