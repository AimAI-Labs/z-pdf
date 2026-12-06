import { ref } from "vue";

export const DEFAULT_SIDEBAR_WIDTH = 416;
export const MIN_SIDEBAR_WIDTH = 320;
export const MAX_SIDEBAR_WIDTH = 760;

export function useResizableSidebar(storageKey = "zpdf.workbench.sidebarWidth") {
  function clampSidebarWidth(raw: number): number {
    if (!Number.isFinite(raw)) return DEFAULT_SIDEBAR_WIDTH;
    const maxAllowed =
      typeof window === "undefined"
        ? MAX_SIDEBAR_WIDTH
        : Math.max(
            MIN_SIDEBAR_WIDTH,
            Math.min(MAX_SIDEBAR_WIDTH, Math.floor(window.innerWidth - 360)),
          );
    return Math.round(Math.min(maxAllowed, Math.max(MIN_SIDEBAR_WIDTH, raw)));
  }

  function readStoredSidebarWidth(): number {
    if (typeof window === "undefined") return DEFAULT_SIDEBAR_WIDTH;
    try {
      const raw = window.localStorage.getItem(storageKey);
      if (!raw) return DEFAULT_SIDEBAR_WIDTH;
      const parsed = Number(raw);
      return Number.isFinite(parsed) ? clampSidebarWidth(parsed) : DEFAULT_SIDEBAR_WIDTH;
    } catch {
      return DEFAULT_SIDEBAR_WIDTH;
    }
  }

  function persistSidebarWidth(width: number): void {
    if (typeof window === "undefined") return;
    try {
      window.localStorage.setItem(storageKey, String(Math.round(width)));
    } catch {
      // 隐私模式下忽略写入失败。
    }
  }

  const sidebarWidth = ref(readStoredSidebarWidth());
  const resizingSidebar = ref(false);
  let sidebarDrag: { pointerId: number; startX: number; startWidth: number } | null = null;

  function startSidebarResize(event: PointerEvent): void {
    if (event.button !== 0) return;
    const handle = event.currentTarget as HTMLElement | null;
    if (!handle) return;
    event.preventDefault();
    sidebarDrag = {
      pointerId: event.pointerId,
      startX: event.clientX,
      startWidth: sidebarWidth.value,
    };
    resizingSidebar.value = true;
    handle.setPointerCapture(event.pointerId);
  }

  function moveSidebarResize(event: PointerEvent): void {
    if (!sidebarDrag || event.pointerId !== sidebarDrag.pointerId) return;
    sidebarWidth.value = clampSidebarWidth(
      sidebarDrag.startWidth + (sidebarDrag.startX - event.clientX),
    );
  }

  function endSidebarResize(event: PointerEvent): void {
    if (!sidebarDrag || event.pointerId !== sidebarDrag.pointerId) return;
    const handle = event.currentTarget as HTMLElement | null;
    if (handle?.hasPointerCapture(event.pointerId)) {
      handle.releasePointerCapture(event.pointerId);
    }
    sidebarDrag = null;
    resizingSidebar.value = false;
    persistSidebarWidth(sidebarWidth.value);
  }

  function resetSidebarWidth(): void {
    sidebarWidth.value = clampSidebarWidth(DEFAULT_SIDEBAR_WIDTH);
    persistSidebarWidth(sidebarWidth.value);
  }

  function handleSidebarResizeKeydown(event: KeyboardEvent): void {
    const step = event.shiftKey ? 48 : 16;
    if (event.key === "ArrowLeft") {
      event.preventDefault();
      sidebarWidth.value = clampSidebarWidth(sidebarWidth.value + step);
      persistSidebarWidth(sidebarWidth.value);
    } else if (event.key === "ArrowRight") {
      event.preventDefault();
      sidebarWidth.value = clampSidebarWidth(sidebarWidth.value - step);
      persistSidebarWidth(sidebarWidth.value);
    } else if (event.key === "Home" || event.key === "Enter") {
      event.preventDefault();
      resetSidebarWidth();
    }
  }

  return {
    sidebarWidth,
    resizingSidebar,
    startSidebarResize,
    moveSidebarResize,
    endSidebarResize,
    resetSidebarWidth,
    handleSidebarResizeKeydown,
  };
}
