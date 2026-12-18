import { computed, shallowRef, watch, type Ref } from "vue";
import { alignControl } from "../canvasAlignment";
import {
  CONTROL_DRAG_MIME,
  MIN_CONTROL_HEIGHT,
  MIN_CONTROL_WIDTH,
  clamp,
  snapValue,
} from "../controlFactory";
import type { CanvasControl, ControlSize } from "../types";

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
  items: Ref<CanvasControl[]>;
  dragSize: Ref<ControlSize | null>;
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
  const activeInteraction = shallowRef<Interaction | null>(null);
  const placement = shallowRef<ReturnType<typeof alignControl>>();
  const dropPreview = computed(() => (activeInteraction.value ? undefined : placement.value));
  const page = computed(() => ({
    width: options.pageWidth.value,
    height: options.pageHeight.value,
    items: options.items.value,
  }));

  watch(options.dragSize, () => {
    if (!activeInteraction.value) placement.value = undefined;
  });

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
      const target = alignControl(
        {
          x: action.origX + dxPt,
          y: action.origY + dyPt,
          width: action.width,
          height: action.height,
        },
        page.value,
        options.zoom.value,
        snap,
        event.altKey,
        action.id,
      );
      placement.value = target;
      options.onUpdateItem(action.id, { x: target.x, y: target.y });
    } else {
      const maxW = options.pageWidth.value - action.origX;
      const maxH = options.pageHeight.value - action.origY;
      const nextW = clamp(snapValue(action.origW + dxPt, snap), MIN_CONTROL_WIDTH, maxW);
      const nextH = clamp(snapValue(action.origH + dyPt, snap), MIN_CONTROL_HEIGHT, maxH);
      options.onUpdateItem(action.id, { width: nextW, height: nextH });
    }
  }

  function stopInteraction(event: PointerEvent): void {
    if (activeInteraction.value?.pointerId !== event.pointerId) return;
    activeInteraction.value = null;
    placement.value = undefined;
  }

  function libraryPlacement(event: DragEvent) {
    const rect = options.sheetRef.value?.getBoundingClientRect();
    if (!rect) return;
    const zoom = options.zoom.value;
    const width = Math.min(options.dragSize.value?.width ?? 0, page.value.width);
    const height = Math.min(options.dragSize.value?.height ?? 0, page.value.height);
    const x = (event.clientX - rect.left) / zoom - width / 2;
    const y = (event.clientY - rect.top) / zoom - height / 2;
    return alignControl(
      { x, y, width, height },
      page.value,
      zoom,
      options.snapToGrid.value,
      event.altKey,
    );
  }

  function handleDragOver(event: DragEvent): void {
    if (!event.dataTransfer?.types.includes(CONTROL_DRAG_MIME)) return;
    event.preventDefault();
    event.dataTransfer.dropEffect = "copy";
    placement.value = libraryPlacement(event);
  }

  function handleDragLeave(event: DragEvent): void {
    if (
      event.relatedTarget instanceof Node &&
      options.sheetRef.value?.contains(event.relatedTarget)
    )
      return;
    if (!activeInteraction.value) placement.value = undefined;
  }

  function handleDrop(event: DragEvent): void {
    placement.value = undefined;
    const raw = event.dataTransfer?.getData(CONTROL_DRAG_MIME);
    if (!raw || !options.sheetRef.value) return;
    event.preventDefault();
    event.stopPropagation();

    try {
      const parsed = JSON.parse(raw) as { kind: "saved" | "preset"; key: string };
      const target = libraryPlacement(event);
      if (!target) return;
      options.onDropLibraryItem({
        kind: parsed.kind,
        key: parsed.key,
        x: target.x + target.width / 2,
        y: target.y + target.height / 2,
      });
    } catch {
      // 忽略非控件拖放载荷
    }
  }

  return {
    placement,
    dropPreview,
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
