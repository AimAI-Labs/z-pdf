import { nextTick, ref, shallowRef, watch, type Ref } from "vue";
import { toast } from "@/components/ui/toast";
import type { Viewport } from "@/lib/pdfjs";
import type { SignaturePlacement } from "../api";

export interface UsePlacementPickerOptions {
  placementEnabled: Ref<boolean | undefined>;
  pageNumber: Ref<number>;
  activeViewport: Ref<Viewport | undefined>;
  activePageReady: Ref<boolean>;
  focusToggle: () => void;
  focusCoordinateInput: () => void;
  onEmitPlacement: (placement: SignaturePlacement | undefined) => void;
  onSyncPage: (pageNumber: number) => void;
}

export function usePlacementPicker(options: UsePlacementPickerOptions) {
  const picking = ref(false);
  const firstCorner = shallowRef<{ pageNumber: number; coords: readonly [number, number] }>();
  const coordinateOpen = ref(false);

  function stopPicking(): void {
    picking.value = false;
    firstCorner.value = undefined;
  }

  function resetPicker(): void {
    stopPicking();
    coordinateOpen.value = false;
  }

  function togglePicking(): void {
    if (picking.value) stopPicking();
    else picking.value = true;
  }

  function acceptPlacement(
    targetPage: number,
    view: Viewport,
    x1: number,
    y1: number,
    x2: number,
    y2: number,
  ): boolean {
    const [minX, minY, maxX, maxY] = view.viewBox;
    const left = Math.min(x1, x2);
    const bottom = Math.min(y1, y2);
    const right = Math.max(x1, x2);
    const top = Math.max(y1, y2);
    if (
      ![left, bottom, right, top].every(Number.isFinite) ||
      left < minX ||
      bottom < minY ||
      right > maxX ||
      top > maxY ||
      left >= right ||
      bottom >= top
    ) {
      toast.error("请选择同一页内两个不同的对角点。");
      return false;
    }
    options.onEmitPlacement({
      pageIndex: targetPage - 1,
      rect: [left, bottom, right, top],
    });
    stopPicking();
    return true;
  }

  function handlePickCorner(payload: {
    pageNumber: number;
    viewport: Viewport;
    x: number;
    y: number;
  }): void {
    const current = firstCorner.value;
    if (!current || current.pageNumber !== payload.pageNumber) {
      firstCorner.value = {
        pageNumber: payload.pageNumber,
        coords: [payload.x, payload.y],
      };
      options.onSyncPage(payload.pageNumber);
      return;
    }
    if (
      acceptPlacement(
        payload.pageNumber,
        payload.viewport,
        current.coords[0],
        current.coords[1],
        payload.x,
        payload.y,
      )
    ) {
      options.focusToggle();
    }
  }

  function handleOpenCoordinateForm(targetPage: number): void {
    options.onSyncPage(targetPage);
    coordinateOpen.value = true;
    void nextTick(() => {
      options.focusCoordinateInput();
    });
  }

  function submitCoordinates(coords: readonly [number, number, number, number]): void {
    const view = options.activeViewport.value;
    if (!view || !options.activePageReady.value) return;
    acceptPlacement(options.pageNumber.value, view, coords[0], coords[1], coords[2], coords[3]);
  }

  watch(options.placementEnabled, (enabled) => {
    if (!enabled) {
      resetPicker();
    }
  });

  return {
    picking,
    firstCorner,
    coordinateOpen,
    stopPicking,
    resetPicker,
    togglePicking,
    handlePickCorner,
    handleOpenCoordinateForm,
    submitCoordinates,
  };
}
