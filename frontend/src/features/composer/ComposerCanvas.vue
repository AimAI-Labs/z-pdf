<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, toRef, useTemplateRef } from "vue";
import CanvasControlRenderer from "./components/CanvasControlRenderer.vue";
import CanvasControlToolbar from "./components/CanvasControlToolbar.vue";
import { useCanvasInteraction } from "./composables/useCanvasInteraction";
import { useCanvasKeyboard } from "./composables/useCanvasKeyboard";
import { useCanvasWheelZoom } from "./composables/useCanvasWheelZoom";
import { GRID_STEP } from "./controlFactory";
import { CONTROL_KIND_META } from "./presets";
import type { CanvasControl } from "./types";

const props = defineProps<{
  pageWidth: number;
  pageHeight: number;
  zoom: number | "fit";
  snapToGrid: boolean;
  items: CanvasControl[];
  selectedId: string | null;
  activeFolderName: string;
  backgroundUrl?: string;
  showBackground?: boolean;
  keyboardDisabled?: boolean;
}>();

const emit = defineEmits<{
  "update:zoom": [zoom: number];
  select: [instanceId: string | null];
  updateItem: [instanceId: string, patch: Partial<CanvasControl>];
  duplicateItem: [instanceId: string];
  saveToFolder: [item: CanvasControl];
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
  dropOver,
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

function itemStyle(item: CanvasControl) {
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
    class="composer-stage relative min-w-0 flex-1 overflow-auto bg-background px-4 py-8 sm:p-12"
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
          dropOver ? 'ring-2 ring-primary' : '',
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
              class="pointer-events-none absolute -top-5 left-0 rounded-full bg-primary px-2 py-0.5 text-[10px] font-medium whitespace-nowrap text-primary-foreground shadow-[0_1px_3px_rgb(0_0_0/0.18)]"
            >
              {{ CONTROL_KIND_META[item.kind].shortLabel }} · {{ item.name }}
            </span>
            <CanvasControlToolbar
              v-else-if="stageRef && !dropOver && !keyboardDisabled"
              :item="item"
              :stage="stageRef"
              :active-folder-name="activeFolderName"
              :page-width="pageWidth"
              :page-height="pageHeight"
              @update="emit('updateItem', item.instanceId, $event)"
              @duplicate="emit('duplicateItem', item.instanceId)"
              @save-to-folder="emit('saveToFolder', item)"
              @remove="emit('deleteItem', item.instanceId)"
            />
            <div
              class="absolute -right-1.5 -bottom-1.5 size-3.5 cursor-nwse-resize rounded-full border-2 border-card bg-primary shadow-[0_1px_3px_rgb(0_0_0/0.18)] pointer-coarse:after:absolute pointer-coarse:after:-inset-2"
              title="拖拽调整尺寸"
              @pointerdown="startResize($event, item)"
            />
          </template>
        </div>
      </div>

      <p
        class="apple-frosted rounded-full border border-foreground/[0.06] px-4 py-1.5 text-center text-[12px] tabular-nums text-muted-foreground shadow-[0_1px_2px_rgb(0_0_0/0.04)]"
      >
        画布尺寸 {{ pageWidth }} × {{ pageHeight }} pt · 缩放 {{ Math.round(zoom * 100) }}%
        <span class="max-[1100px]:hidden">
          · Ctrl + 滚轮缩放 · 方向键微调（Shift + 方向键 8pt）</span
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
