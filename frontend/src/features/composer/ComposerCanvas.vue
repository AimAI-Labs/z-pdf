<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, useTemplateRef } from "vue";
import { CONTROL_KIND_META } from "./presets";
import type { BlockField, BlockText, CanvasControl } from "./types";

const props = defineProps<{
  pageWidth: number;
  pageHeight: number;
  zoom: number;
  snapToGrid: boolean;
  items: CanvasControl[];
  selectedId: string | null;
  backgroundUrl?: string;
  showBackground?: boolean;
  backgroundOpacity?: number;
}>();

const emit = defineEmits<{
  select: [instanceId: string | null];
  updateItem: [instanceId: string, patch: Partial<CanvasControl>];
  deleteItem: [instanceId: string];
  dropLibraryItem: [payload: { kind: "saved" | "preset"; key: string; x: number; y: number }];
}>();

const sheetRef = useTemplateRef<HTMLDivElement>("sheetRef");
const dropOver = ref(false);

const GRID_STEP = 8;

type Interaction =
  | {
      type: "move";
      id: string;
      pointerId: number;
      startX: number;
      startY: number;
      origX: number;
      origY: number;
      width: number;
      height: number;
    }
  | {
      type: "resize";
      id: string;
      pointerId: number;
      startX: number;
      startY: number;
      origX: number;
      origY: number;
      origW: number;
      origH: number;
    };

let activeInteraction: Interaction | null = null;

const sheetStyle = computed(() => ({
  width: `${Math.round(props.pageWidth * props.zoom)}px`,
  height: `${Math.round(props.pageHeight * props.zoom)}px`,
}));

function snap(value: number): number {
  if (!props.snapToGrid) return Math.round(value * 10) / 10;
  return Math.round(value / GRID_STEP) * GRID_STEP;
}

function clamp(value: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, value));
}

function itemStyle(item: CanvasControl) {
  return {
    left: `${item.x * props.zoom}px`,
    top: `${item.y * props.zoom}px`,
    width: `${item.width * props.zoom}px`,
    height: `${item.height * props.zoom}px`,
  };
}

function displayFontSize(item: CanvasControl, fallback: number): number {
  const raw = item.fontSize;
  if (typeof raw !== "number" || !Number.isFinite(raw) || raw <= 0) {
    return fallback;
  }
  if (raw > 48) {
    return Math.max(6, Math.min(48, Math.round(item.height * 0.65 * 10) / 10));
  }
  return Math.max(6, Math.min(48, Math.round(raw * 10) / 10));
}

function blockTextStyle(bt: BlockText) {
  const fontSize = Math.max(6, Math.min(48, Math.round((bt.fontSize || 10.5) * 10) / 10));
  return {
    left: `${bt.x * props.zoom}px`,
    top: `${bt.y * props.zoom}px`,
    width: `${bt.width * props.zoom}px`,
    height: `${bt.height * props.zoom}px`,
    fontSize: `${fontSize * props.zoom}px`,
    fontWeight: bt.bold ? 600 : 400,
    justifyContent:
      bt.align === "CENTER" ? "center" : bt.align === "RIGHT" ? "flex-end" : "flex-start",
  };
}

function blockFieldStyle(bf: BlockField) {
  const fontSize = Math.max(6, Math.min(48, Math.round((bf.fontSize || 10.5) * 10) / 10));
  return {
    left: `${bf.x * props.zoom}px`,
    top: `${bf.y * props.zoom}px`,
    width: `${bf.width * props.zoom}px`,
    height: `${bf.height * props.zoom}px`,
    fontSize: `${fontSize * props.zoom}px`,
  };
}

function blockFieldPlaceholder(bf: BlockField): string {
  if (typeof bf.defaultValue === "string" && bf.defaultValue) {
    return bf.defaultValue;
  }
  return bf.placeholder || bf.label || (bf.kind === "DATE" ? "YYYY-MM-DD" : "");
}

function textFieldPreviewText(item: CanvasControl): string {
  if (typeof item.defaultValue === "string" && item.defaultValue) {
    return item.defaultValue;
  }
  if (item.placeholder) {
    return item.placeholder;
  }
  const noOuterLabel = !item.labelPosition || item.labelPosition === "NONE";
  if (noOuterLabel && item.label) {
    return item.label;
  }
  if (item.kind === "DATE") {
    return "YYYY-MM-DD";
  }
  if (noOuterLabel && item.name) {
    return item.name;
  }
  return "";
}

function startMove(event: PointerEvent, item: CanvasControl) {
  if (event.button !== 0) return;
  event.stopPropagation();
  emit("select", item.instanceId);

  const target = event.currentTarget as HTMLElement;
  target.setPointerCapture(event.pointerId);
  activeInteraction = {
    type: "move",
    id: item.instanceId,
    pointerId: event.pointerId,
    startX: event.clientX,
    startY: event.clientY,
    origX: item.x,
    origY: item.y,
    width: item.width,
    height: item.height,
  };
}

function startResize(event: PointerEvent, item: CanvasControl) {
  if (event.button !== 0) return;
  event.stopPropagation();
  emit("select", item.instanceId);

  const target = event.currentTarget as HTMLElement;
  target.setPointerCapture(event.pointerId);
  activeInteraction = {
    type: "resize",
    id: item.instanceId,
    pointerId: event.pointerId,
    startX: event.clientX,
    startY: event.clientY,
    origX: item.x,
    origY: item.y,
    origW: item.width,
    origH: item.height,
  };
}

function handlePointerMove(event: PointerEvent) {
  const action = activeInteraction;
  if (!action || action.pointerId !== event.pointerId) return;
  const dxPt = (event.clientX - action.startX) / props.zoom;
  const dyPt = (event.clientY - action.startY) / props.zoom;

  if (action.type === "move") {
    const nextX = clamp(snap(action.origX + dxPt), 0, Math.max(0, props.pageWidth - action.width));
    const nextY = clamp(
      snap(action.origY + dyPt),
      0,
      Math.max(0, props.pageHeight - action.height),
    );
    emit("updateItem", action.id, { x: nextX, y: nextY });
  } else {
    const minH = 8;
    const minW = 20;
    const maxW = props.pageWidth - action.origX;
    const maxH = props.pageHeight - action.origY;
    const nextW = clamp(snap(action.origW + dxPt), minW, maxW);
    const nextH = clamp(snap(action.origH + dyPt), minH, maxH);
    emit("updateItem", action.id, { width: nextW, height: nextH });
  }
}

function stopInteraction(event: PointerEvent) {
  if (!activeInteraction || activeInteraction.pointerId !== event.pointerId) return;
  activeInteraction = null;
}

function handleDragOver(event: DragEvent) {
  if (!event.dataTransfer?.types.includes("application/x-zpdf-control")) return;
  event.preventDefault();
  event.dataTransfer.dropEffect = "copy";
  dropOver.value = true;
}

function handleDragLeave() {
  dropOver.value = false;
}

function handleDrop(event: DragEvent) {
  dropOver.value = false;
  const raw = event.dataTransfer?.getData("application/x-zpdf-control");
  if (!raw || !sheetRef.value) return;
  event.preventDefault();
  event.stopPropagation();

  try {
    const parsed = JSON.parse(raw) as { kind: "saved" | "preset"; key: string };
    const rect = sheetRef.value.getBoundingClientRect();
    const xPt = clamp((event.clientX - rect.left) / props.zoom, 0, props.pageWidth - 20);
    const yPt = clamp((event.clientY - rect.top) / props.zoom, 0, props.pageHeight - 12);
    emit("dropLibraryItem", {
      kind: parsed.kind,
      key: parsed.key,
      x: snap(xPt),
      y: snap(yPt),
    });
  } catch {
    // 忽略非控件拖放载荷
  }
}

function handleKeyDown(event: KeyboardEvent) {
  if (!props.selectedId) return;
  const target = event.target as HTMLElement | null;
  if (
    target &&
    (target.tagName === "INPUT" ||
      target.tagName === "TEXTAREA" ||
      target.tagName === "SELECT" ||
      target.isContentEditable)
  ) {
    return;
  }

  const item = props.items.find((c) => c.instanceId === props.selectedId);
  if (!item) return;

  if (event.key === "Delete" || event.key === "Backspace") {
    event.preventDefault();
    emit("deleteItem", item.instanceId);
    return;
  }

  const step = event.shiftKey ? GRID_STEP : 1;
  let dx = 0;
  let dy = 0;
  if (event.key === "ArrowLeft") dx = -step;
  else if (event.key === "ArrowRight") dx = step;
  else if (event.key === "ArrowUp") dy = -step;
  else if (event.key === "ArrowDown") dy = step;
  else return;

  event.preventDefault();
  emit("updateItem", item.instanceId, {
    x: clamp(item.x + dx, 0, Math.max(0, props.pageWidth - item.width)),
    y: clamp(item.y + dy, 0, Math.max(0, props.pageHeight - item.height)),
  });
}

onMounted(() => {
  window.addEventListener("keydown", handleKeyDown);
});

onBeforeUnmount(() => {
  window.removeEventListener("keydown", handleKeyDown);
});
</script>

<template>
  <div
    class="composer-stage relative flex-1 overflow-auto bg-background p-6 sm:p-10"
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
          :style="{ opacity: backgroundOpacity ?? 0.55 }"
          class="pointer-events-none absolute inset-0 size-full select-none object-fill"
        />

        <div
          v-for="item in items"
          :key="item.instanceId"
          :style="itemStyle(item)"
          :class="[
            'group absolute cursor-move box-border',
            selectedId === item.instanceId
              ? 'z-20 ring-2 ring-primary ring-offset-1'
              : 'z-10 hover:ring-1 hover:ring-primary/50',
          ]"
          @pointerdown="startMove($event, item)"
          @pointermove="handlePointerMove"
          @pointerup="stopInteraction"
          @pointercancel="stopInteraction"
        >
          <!-- 静态标签 / 标题 -->
          <div
            v-if="item.kind === 'LABEL'"
            :style="{
              fontSize: `${displayFontSize(item, 12) * zoom}px`,
              fontWeight: item.bold ? 600 : 400,
              justifyContent:
                item.align === 'CENTER'
                  ? 'center'
                  : item.align === 'RIGHT'
                    ? 'flex-end'
                    : 'flex-start',
            }"
            class="flex h-full w-full items-center overflow-hidden px-0.5 text-[#1d1d1f]"
          >
            <span class="truncate">{{ item.defaultValue || item.label || "静态文本" }}</span>
          </div>

          <!-- 水平分隔线 -->
          <div v-else-if="item.kind === 'DIVIDER'" class="flex h-full w-full items-center">
            <div class="h-px w-full bg-[#d2d2d7]" />
          </div>

          <!-- 表格框线复合区块 -->
          <div
            v-else-if="item.kind === 'TABLE_BLOCK'"
            class="relative h-full w-full overflow-hidden bg-white/95 box-border"
            :style="{
              border:
                (item.borderWidth ?? 0.75) > 0
                  ? `${Math.max(0.75, (item.borderWidth ?? 0.75) * zoom)}px solid #333333`
                  : '1px dashed #d2d2d7',
            }"
          >
            <div
              v-for="(bt, idx) in item.blockTexts ?? []"
              :key="`bt-${idx}`"
              :style="blockTextStyle(bt)"
              class="pointer-events-none absolute flex items-center overflow-hidden text-[#1d1d1f]"
            >
              <span class="truncate">{{ bt.text }}</span>
            </div>

            <div
              v-for="(bf, idx) in item.blockFields ?? []"
              :key="`bf-${idx}`"
              :style="blockFieldStyle(bf)"
              class="pointer-events-none absolute overflow-hidden"
            >
              <div
                v-if="bf.kind === 'CHECKBOX'"
                class="flex h-full w-full items-center gap-1 px-0.5 text-[#1d1d1f]"
              >
                <span
                  class="flex shrink-0 items-center justify-center rounded-[2px] border border-[#b8b8bf] bg-[#fafafc]/90"
                  :style="{
                    width: `${Math.min(12, bf.height) * zoom}px`,
                    height: `${Math.min(12, bf.height) * zoom}px`,
                  }"
                >
                  <span v-if="bf.defaultValue === true" class="text-[9px] font-bold text-primary">
                    ✓
                  </span>
                </span>
                <span class="truncate">{{ bf.placeholder || bf.label }}</span>
              </div>

              <div
                v-else-if="bf.kind === 'SIGNATURE'"
                class="flex h-full w-full items-center justify-center rounded-[2px] border border-dashed border-[#0066cc] bg-[#f5f9ff]/85 px-1 text-[#6e6e73]"
              >
                <span class="truncate">{{ bf.placeholder || bf.label || "签章处" }}</span>
              </div>

              <div
                v-else
                :class="[
                  'flex h-full w-full rounded-[2px] border border-[#d2d2d7] bg-[#fafafc]/85 px-1',
                  bf.kind === 'TEXTAREA' ? 'items-start py-0.5' : 'items-center',
                ]"
              >
                <span
                  :class="[
                    'truncate w-full',
                    typeof bf.defaultValue === 'string' && bf.defaultValue
                      ? 'text-[#1d1d1f]'
                      : 'text-[#9e9ea6]',
                  ]"
                >
                  {{ blockFieldPlaceholder(bf) }}
                </span>
              </div>
            </div>
          </div>

          <!-- 交互表单控件预览 -->
          <div
            v-else
            :class="[
              'flex h-full w-full overflow-hidden',
              item.labelPosition === 'TOP'
                ? 'flex-col gap-0.5'
                : item.labelPosition === 'LEFT'
                  ? 'flex-row items-center gap-1.5'
                  : 'flex-row items-stretch',
            ]"
          >
            <span
              v-if="
                item.kind !== 'CHECKBOX' &&
                item.labelPosition &&
                item.labelPosition !== 'NONE' &&
                item.label
              "
              :style="
                item.labelPosition === 'LEFT' && item.labelWidth
                  ? { width: `${item.labelWidth * zoom}px`, fontSize: `${9.5 * zoom}px` }
                  : { fontSize: `${9.5 * zoom}px` }
              "
              class="shrink-0 truncate leading-tight text-[#1d1d1f]"
            >
              {{ item.label }}
              <span v-if="item.required" class="text-destructive">*</span>
            </span>

            <!-- CHECKBOX -->
            <div
              v-if="item.kind === 'CHECKBOX'"
              class="flex min-w-0 flex-1 items-center gap-1.5 px-0.5 text-[#1d1d1f]"
              :style="{ fontSize: `${Math.min(displayFontSize(item, 10.5), 12) * zoom}px` }"
            >
              <span
                class="flex shrink-0 items-center justify-center rounded-[2px] border border-[#b8b8bf] bg-[#fafafc]/90"
                :style="{
                  width: `${Math.min(14, item.height) * zoom}px`,
                  height: `${Math.min(14, item.height) * zoom}px`,
                }"
              >
                <span v-if="item.defaultValue === true" class="text-[10px] font-bold text-primary">
                  ✓
                </span>
              </span>
              <span class="truncate">{{ item.placeholder || item.label }}</span>
            </div>

            <!-- RADIO -->
            <div
              v-else-if="item.kind === 'RADIO'"
              :class="[
                'flex min-w-0 flex-1 gap-2 overflow-hidden px-0.5 text-[#1d1d1f]',
                item.radioDirection === 'vertical'
                  ? 'flex-col justify-center gap-0.5'
                  : 'flex-row items-center',
              ]"
              :style="{ fontSize: `${Math.min(displayFontSize(item, 10), 11) * zoom}px` }"
            >
              <div
                v-for="(opt, idx) in item.options?.length
                  ? item.options
                  : [
                      { value: '1', label: '选项一' },
                      { value: '2', label: '选项二' },
                    ]"
                :key="idx"
                class="flex min-w-0 items-center gap-1"
              >
                <span
                  class="flex shrink-0 items-center justify-center rounded-full border border-[#b8b8bf] bg-[#fafafc]/90"
                  :style="{ width: `${11 * zoom}px`, height: `${11 * zoom}px` }"
                >
                  <span
                    v-if="item.defaultValue === opt.value || item.defaultValue === opt.label"
                    class="size-1.5 rounded-full bg-primary"
                  />
                </span>
                <span class="truncate">{{ opt.label }}</span>
              </div>
            </div>

            <!-- SIGNATURE -->
            <div
              v-else-if="item.kind === 'SIGNATURE'"
              class="flex min-h-0 min-w-0 flex-1 items-center justify-center rounded-[2px] border border-dashed border-[#0066cc] bg-[#f5f9ff]/85 px-2 text-center text-[#6e6e73]"
              :style="{ fontSize: `${Math.min(displayFontSize(item, 10.5), 11) * zoom}px` }"
            >
              <span class="truncate">{{ item.placeholder || item.label || "签章域" }}</span>
            </div>

            <!-- SELECT -->
            <div
              v-else-if="item.kind === 'SELECT'"
              class="flex min-h-0 min-w-0 flex-1 items-center justify-between rounded-[2px] border border-[#d2d2d7] bg-[#fafafc]/90 px-1.5 text-[#1d1d1f]"
              :style="{ fontSize: `${displayFontSize(item, 10.5) * zoom}px` }"
            >
              <span class="truncate">
                {{
                  item.options?.find(
                    (o) => o.value === item.defaultValue || o.label === item.defaultValue,
                  )?.label ||
                  item.options?.[0]?.label ||
                  ((!item.labelPosition || item.labelPosition === "NONE") && item.label) ||
                  "请选择"
                }}
              </span>
              <span class="ml-1 text-[9px] text-muted-foreground">▾</span>
            </div>

            <!-- TEXT / TEXTAREA / DATE -->
            <div
              v-else
              :class="[
                'flex min-h-0 min-w-0 flex-1 rounded-[2px] border border-[#d2d2d7] bg-[#fafafc]/88 px-1.5 py-0.5 text-[#1d1d1f]',
                item.kind === 'TEXTAREA' ? 'items-start' : 'items-center',
              ]"
              :style="{ fontSize: `${displayFontSize(item, 10.5) * zoom}px` }"
            >
              <span
                :class="[
                  'truncate w-full',
                  typeof item.defaultValue === 'string' && item.defaultValue
                    ? 'text-[#1d1d1f]'
                    : 'text-[#9e9ea6]',
                  item.align === 'CENTER'
                    ? 'text-center'
                    : item.align === 'RIGHT'
                      ? 'text-right'
                      : 'text-left',
                ]"
              >
                {{ textFieldPreviewText(item) }}
              </span>
            </div>
          </div>

          <!-- 选中角标提示 & 缩放手柄 -->
          <span
            v-if="selectedId === item.instanceId"
            class="pointer-events-none absolute -top-5 left-0 rounded bg-primary px-1.5 py-0.5 text-[10px] font-medium whitespace-nowrap text-white"
          >
            {{ CONTROL_KIND_META[item.kind].shortLabel }} · {{ item.name }}
          </span>
          <div
            v-if="selectedId === item.instanceId"
            class="absolute -right-1.5 -bottom-1.5 size-3 cursor-nwse-resize rounded-xs border border-white bg-primary"
            title="拖拽调整尺寸"
            @pointerdown="startResize($event, item)"
            @pointermove="handlePointerMove"
            @pointerup="stopInteraction"
            @pointercancel="stopInteraction"
          />
        </div>
      </div>

      <p class="text-[11px] tabular-nums text-muted-foreground">
        画布尺寸 {{ pageWidth }} × {{ pageHeight }} pt · 缩放 {{ Math.round(zoom * 100) }}% ·
        选中控件可用方向键微调（Shift+方向键 8pt）
      </p>
    </div>
  </div>
</template>

<style scoped>
.canvas-grid {
  background-image: radial-gradient(circle, rgb(0 0 0 / 12%) 0.75px, transparent 0.75px);
  background-size: 16px 16px;
}
</style>
