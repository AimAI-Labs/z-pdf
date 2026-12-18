import { computed, ref, shallowRef, type Ref } from "vue";
import {
  CONTROL_DRAG_MIME,
  MIN_CONTROL_HEIGHT,
  MIN_CONTROL_WIDTH,
  clamp,
  snapValue,
} from "../controlFactory";
import type { CanvasControl } from "../types";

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

export interface UseCanvasInteractionOptions {
  sheetRef: Ref<HTMLElement | null>;
  pageWidth: Ref<number>;
  pageHeight: Ref<number>;
  zoom: Ref<number>;
  snapToGrid: Ref<boolean>;
  onSelect: (instanceId: string | null) => void;
  onUpdateItem: (instanceId: string, patch: Partial<CanvasControl>) => void;
  onDropLibraryItem: (payload: {
    kind: "saved" | "preset";
    key: string;
    x: number;
    y: number;
  }) => void;
}

export function useCanvasInteraction(options: UseCanvasInteractionOptions) {
  const dropOver = ref(false);
  const activeInteraction = shallowRef<Interaction | null>(null);

  function startMove(event: PointerEvent, item: CanvasControl): void {
    if (event.button !== 0) return;
    event.stopPropagation();
    options.onSelect(item.instanceId);

    // Keep clicks on the original text element so double-click can enter editing.
    const target = event.target as Element;
    target.setPointerCapture(event.pointerId);
    activeInteraction.value = {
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

  function startResize(event: PointerEvent, item: CanvasControl): void {
    if (event.button !== 0) return;
    event.stopPropagation();
    options.onSelect(item.instanceId);

    const target = event.currentTarget as HTMLElement;
    target.setPointerCapture(event.pointerId);
    activeInteraction.value = {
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

  function handlePointerMove(event: PointerEvent): void {
    const action = activeInteraction.value;
    if (!action || action.pointerId !== event.pointerId) return;
    const dxPt = (event.clientX - action.startX) / options.zoom.value;
    const dyPt = (event.clientY - action.startY) / options.zoom.value;
    const snap = options.snapToGrid.value;

    if (action.type === "move") {
      const nextX = clamp(
        snapValue(action.origX + dxPt, snap),
        0,
        Math.max(0, options.pageWidth.value - action.width),
      );
      const nextY = clamp(
        snapValue(action.origY + dyPt, snap),
        0,
        Math.max(0, options.pageHeight.value - action.height),
      );
      options.onUpdateItem(action.id, { x: nextX, y: nextY });
    } else {
      const maxW = options.pageWidth.value - action.origX;
      const maxH = options.pageHeight.value - action.origY;
      const nextW = clamp(snapValue(action.origW + dxPt, snap), MIN_CONTROL_WIDTH, maxW);
      const nextH = clamp(snapValue(action.origH + dyPt, snap), MIN_CONTROL_HEIGHT, maxH);
      options.onUpdateItem(action.id, { width: nextW, height: nextH });
    }
  }

  function stopInteraction(event: PointerEvent): void {
    if (activeInteraction.value?.pointerId === event.pointerId) activeInteraction.value = null;
  }

  function handleDragOver(event: DragEvent): void {
    if (!event.dataTransfer?.types.includes(CONTROL_DRAG_MIME)) return;
    event.preventDefault();
    event.dataTransfer.dropEffect = "copy";
    dropOver.value = true;
  }

  function handleDragLeave(): void {
    dropOver.value = false;
  }

  function handleDrop(event: DragEvent): void {
    dropOver.value = false;
    const raw = event.dataTransfer?.getData(CONTROL_DRAG_MIME);
    if (!raw || !options.sheetRef.value) return;
    event.preventDefault();
    event.stopPropagation();

    try {
      const parsed = JSON.parse(raw) as { kind: "saved" | "preset"; key: string };
      const rect = options.sheetRef.value.getBoundingClientRect();
      const xPt = clamp(
        (event.clientX - rect.left) / options.zoom.value,
        0,
        options.pageWidth.value - 20,
      );
      const yPt = clamp(
        (event.clientY - rect.top) / options.zoom.value,
        0,
        options.pageHeight.value - 12,
      );
      options.onDropLibraryItem({
        kind: parsed.kind,
        key: parsed.key,
        x: snapValue(xPt, options.snapToGrid.value),
        y: snapValue(yPt, options.snapToGrid.value),
      });
    } catch {
      // 忽略非控件拖放载荷
    }
  }

  return {
    dropOver,
    interacting: computed(() => activeInteraction.value !== null),
    startMove,
    startResize,
    handlePointerMove,
    stopInteraction,
    handleDragOver,
    handleDragLeave,
    handleDrop,
  };
}
