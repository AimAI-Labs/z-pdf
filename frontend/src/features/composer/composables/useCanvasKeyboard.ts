import { onBeforeUnmount, onMounted, type Ref } from "vue";
import { GRID_STEP, clamp } from "../controlFactory";
import type { CanvasControl } from "../types";

export interface UseCanvasKeyboardOptions {
  selectedId: Ref<string | null>;
  items: Ref<CanvasControl[]>;
  pageWidth: Ref<number>;
  pageHeight: Ref<number>;
  disabled?: () => boolean;
  onUpdateItem: (instanceId: string, patch: Partial<CanvasControl>) => void;
  onDeleteItem: (instanceId: string) => void;
  onDeselect: () => void;
}

export function useCanvasKeyboard(options: UseCanvasKeyboardOptions) {
  function handleKeyDown(event: KeyboardEvent): void {
    if (
      event.defaultPrevented ||
      event.isComposing ||
      options.disabled?.() ||
      !options.selectedId.value
    )
      return;
    const target = event.target as HTMLElement | null;
    if (
      target &&
      (target.tagName === "INPUT" ||
        target.tagName === "TEXTAREA" ||
        target.tagName === "SELECT" ||
        target.isContentEditable ||
        target.closest('[role="dialog"], [role="listbox"]') ||
        (event.key !== "Escape" && target.closest('[role="toolbar"]')))
    ) {
      return;
    }

    const item = options.items.value.find((c) => c.instanceId === options.selectedId.value);
    if (!item) return;

    if (event.key === "Escape") {
      options.onDeselect();
      return;
    }

    if (event.key === "Delete" || event.key === "Backspace") {
      event.preventDefault();
      options.onDeleteItem(item.instanceId);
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
    options.onUpdateItem(item.instanceId, {
      x: clamp(item.x + dx, 0, Math.max(0, options.pageWidth.value - item.width)),
      y: clamp(item.y + dy, 0, Math.max(0, options.pageHeight.value - item.height)),
    });
  }

  onMounted(() => {
    window.addEventListener("keydown", handleKeyDown);
  });

  onBeforeUnmount(() => {
    window.removeEventListener("keydown", handleKeyDown);
  });
}
