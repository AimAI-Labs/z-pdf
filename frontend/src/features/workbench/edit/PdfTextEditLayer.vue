<script setup lang="ts">
import { computed, inject, nextTick, onBeforeUnmount, ref, useTemplateRef } from "vue";
import type { Viewport } from "@/lib/pdfjs";
import { clientPointToPdf, rectangleStyle } from "../preview/pdfCoords";
import { PREVIEW_OVERLAY_KEY } from "../preview/previewContext";
import type { TextBlock } from "./textBlocks";
import { MAX_TEXT_EDIT_LENGTH } from "./useTextEditing";

const props = defineProps<{
  pageNumber: number;
  viewport?: Viewport;
  pageReady: boolean;
  renderError: string;
  paper: HTMLElement | null;
  blocks: readonly TextBlock[];
}>();

const overlay = inject(PREVIEW_OVERLAY_KEY)!;
const editing = overlay.textEdit!;

const container = useTemplateRef<HTMLElement>("container");
const editingKey = ref<string | null>(null);
const editValue = ref("");

interface DragState {
  block: TextBlock;
  startPdf: { x: number; y: number };
  originDx: number;
  originDy: number;
  pointerId: number;
  moved: boolean;
}

const drag = ref<DragState | null>(null);
// 拖动结束后浏览器仍可能派发 dblclick，用短标记避免刚拖完就进入编辑态。
let justDragged = false;

const visibleBlocks = computed(() => {
  const view = props.viewport;
  if (!view || props.renderError) return [];
  return props.blocks.map((block) => {
    const draft = editing.draftOf(block);
    const offsetX = draft.dx;
    const offsetY = draft.dy;
    const rect = {
      x1: block.bbox.x1 + offsetX,
      y1: block.bbox.y1 + offsetY,
      x2: block.bbox.x2 + offsetX,
      y2: block.bbox.y2 + offsetY,
    };
    const style = rectangleStyle(view, [rect.x1, rect.y1, rect.x2, rect.y2], 4);
    const topPx = Number.parseFloat(style.top);
    return {
      block,
      draft,
      style,
      tagBelow: Number.isFinite(topPx) && topPx < 22,
      moved: offsetX !== 0 || offsetY !== 0,
      dragging: drag.value?.block.key === block.key && drag.value?.moved === true,
      selected: editing.selectedKey.value === block.key,
      error: editing.errorKey.value === block.key,
    };
  });
});

function bounds() {
  // 编辑层自身与页面等尺寸（inset: 0），直接取自身包围盒，避免依赖外部传入的画布节点。
  return container.value?.getBoundingClientRect() ?? props.paper?.getBoundingClientRect();
}

function pointOf(event: PointerEvent | MouseEvent, clamp = false) {
  const view = props.viewport;
  const box = bounds();
  if (!view || !box || !box.width) return undefined;
  return clientPointToPdf(event.clientX, event.clientY, box, view, clamp ? { clamp: true } : {});
}

function handlePointerDown(event: PointerEvent, block: TextBlock) {
  if (event.button !== 0 || editing.enabled.value !== true) return;
  if (editingKey.value && editingKey.value !== block.key) commitEditing();
  if (editingKey.value === block.key) return;
  const point = pointOf(event);
  if (!point) return;
  const draft = editing.draftOf(block);
  editing.select(block.key);
  drag.value = {
    block,
    startPdf: { x: point.x, y: point.y },
    originDx: draft.dx,
    originDy: draft.dy,
    pointerId: event.pointerId,
    moved: false,
  };
  // 监听挂在 window 上：不依赖指针捕获，指针移出块或页面外也能继续拖动。
  window.addEventListener("pointermove", handlePointerMove);
  window.addEventListener("pointerup", handlePointerUp);
  window.addEventListener("pointercancel", handlePointerUp);
}

function stopListening() {
  window.removeEventListener("pointermove", handlePointerMove);
  window.removeEventListener("pointerup", handlePointerUp);
  window.removeEventListener("pointercancel", handlePointerUp);
}

onBeforeUnmount(stopListening);

function handlePointerMove(event: PointerEvent) {
  const state = drag.value;
  if (!state || state.pointerId !== event.pointerId) return;
  const point = pointOf(event, true);
  if (!point) return;
  const dx = point.x - state.startPdf.x;
  const dy = point.y - state.startPdf.y;
  if (!state.moved && Math.abs(dx) < 1.2 && Math.abs(dy) < 1.2) return;
  state.moved = true;
  editing.moveTo(state.block, state.originDx + dx, state.originDy + dy);
}

function handlePointerUp(event: PointerEvent) {
  const state = drag.value;
  if (!state || state.pointerId !== event.pointerId) return;
  stopListening();
  if (state.moved) {
    justDragged = true;
    window.setTimeout(() => {
      justDragged = false;
    }, 250);
  }
  drag.value = null;
}

async function startEditing(block: TextBlock) {
  if (editing.enabled.value !== true || justDragged) return;
  editingKey.value = block.key;
  editValue.value = editing.draftOf(block).text;
  await nextTick();
  const input = container.value?.querySelector<HTMLInputElement>("input");
  input?.focus();
  input?.select();
}

function commitEditing() {
  const key = editingKey.value;
  if (!key) return;
  const block = editing.blockOf(key);
  editingKey.value = null;
  if (block) editing.updateText(block, editValue.value);
}

function cancelEditing() {
  editingKey.value = null;
  editValue.value = "";
}

function handleContainerKeydown(event: KeyboardEvent) {
  if (event.key === "Escape" && editingKey.value) {
    event.stopPropagation();
    cancelEditing();
    return;
  }
  if (event.key === "Enter" && editingKey.value) {
    event.preventDefault();
    commitEditing();
    return;
  }
  if (event.key !== "Delete" && event.key !== "Backspace") return;
  const key = editing.selectedKey.value;
  if (!key || editingKey.value) return;
  const target = event.target as HTMLElement | null;
  if (target?.closest("input, textarea, [contenteditable]")) return;
  const block = editing.blockOf(key);
  if (!block) return;
  event.preventDefault();
  event.stopPropagation();
  editing.removeBlock(block);
}
</script>

<template>
  <div
    v-if="editing.enabled.value && pageReady && !renderError && !overlay.picking.value"
    ref="container"
    class="text-edit-layer"
    tabindex="-1"
    role="group"
    aria-label="页面文本编辑"
    @keydown="handleContainerKeydown"
  >
    <div
      v-for="item in visibleBlocks"
      :key="item.block.key"
      class="text-edit-block"
      :class="{
        selected: item.selected,
        moved: item.moved,
        dragging: item.dragging,
        removed: item.draft.removed,
        dirty: item.draft.text !== item.block.text || item.moved,
        error: item.error,
      }"
      :style="item.style"
      role="button"
      tabindex="0"
      :aria-label="`编辑文本 ${item.block.text}`"
      @pointerdown="handlePointerDown($event, item.block)"
      @dblclick.stop="startEditing(item.block)"
      @keydown.enter.prevent.stop="startEditing(item.block)"
    >
      <input
        v-if="editingKey === item.block.key"
        v-model="editValue"
        class="text-edit-input"
        type="text"
        :maxlength="MAX_TEXT_EDIT_LENGTH"
        spellcheck="false"
        :style="{ fontSize: `${Math.max(10, item.block.fontSize)}px` }"
        @pointerdown.stop
        @dblclick.stop
        @keydown.stop
        @keydown.enter.prevent.stop="commitEditing"
        @keydown.esc.prevent.stop="cancelEditing"
        @blur="commitEditing"
      />
      <span v-else-if="item.draft.removed" class="text-edit-tag" :class="{ below: item.tagBelow }"
        >将删除</span
      >
      <span
        v-else-if="item.draft.text !== item.block.text || item.moved"
        class="text-edit-preview"
        >{{ item.draft.text }}</span
      >
    </div>
  </div>
</template>

<style scoped>
.text-edit-layer {
  position: absolute;
  inset: 0;
  overflow: hidden;
  outline: none;
  /* 编辑态禁止文本选择，避免拖动时选中底层 PDF 文本。 */
  user-select: none;
  -webkit-user-select: none;
}
.text-edit-block {
  position: absolute;
  /* 编辑态默认给出弱提示框，让用户知道哪些文本可点。 */
  border: 1px dashed color-mix(in oklab, var(--primary) 30%, transparent);
  background: color-mix(in oklab, var(--primary) 5%, transparent);
  border-radius: 2px;
  cursor: pointer;
  transition:
    background-color 120ms ease-out,
    border-color 120ms ease-out;
}
.text-edit-block:hover {
  border-color: color-mix(in oklab, var(--primary) 70%, transparent);
  background: color-mix(in oklab, var(--primary) 10%, transparent);
}
.text-edit-block.selected {
  border-color: var(--primary);
  border-style: solid;
  background: color-mix(in oklab, var(--primary) 14%, transparent);
}
.text-edit-block.dirty {
  border-color: var(--color-amber-600, #d97706);
  background: color-mix(in oklab, var(--color-amber-500, #f59e0b) 12%, transparent);
}
.text-edit-block.dragging {
  cursor: grabbing;
}
.text-edit-block.error {
  border-color: var(--color-red-600, #dc2626);
  border-style: solid;
  background: color-mix(in oklab, var(--color-red-500, #ef4444) 16%, transparent);
  box-shadow: 0 0 0 2px color-mix(in oklab, var(--color-red-500, #ef4444) 28%, transparent);
}
.text-edit-block.removed {
  border-color: var(--color-red-600, #dc2626);
  border-style: solid;
  background: color-mix(in oklab, var(--color-red-500, #ef4444) 12%, transparent);
  text-decoration: line-through;
}
.text-edit-input {
  position: absolute;
  inset: -2px auto auto -2px;
  width: max(100%, 8rem);
  padding: 0 4px;
  border: 1px solid var(--primary);
  border-radius: 2px;
  background: var(--background);
  color: var(--foreground);
  line-height: 1.25;
  box-shadow: 0 2px 8px rgb(0 0 0 / 18%);
  outline: none;
}
.text-edit-preview {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  padding: 0 4px;
  overflow: hidden;
  white-space: pre;
  font-size: 0.75rem;
  line-height: 1.2;
  color: var(--color-amber-700, #b45309);
  background: var(--background);
  text-overflow: ellipsis;
  pointer-events: none;
}
.text-edit-tag {
  position: absolute;
  top: -1.35rem;
  left: 0;
  padding: 0 6px;
  border-radius: 9999px;
  background: var(--color-red-600, #dc2626);
  color: #ffffff;
  font-size: 10px;
  line-height: 1.5;
  white-space: nowrap;
  pointer-events: none;
}
.text-edit-tag.below {
  top: calc(100% + 2px);
}
@media (prefers-reduced-motion: reduce) {
  .text-edit-block {
    transition: none;
  }
}
</style>
