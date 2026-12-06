import { nextTick, onBeforeUnmount, ref, watch, type Ref } from "vue";
import { WHEEL_ZOOM_THRESHOLD, normalizeWheelDeltaY, stepZoom } from "../previewZoom";
import { useVisiblePagesObserver } from "./useVisiblePagesObserver";

export interface UsePreviewViewportOptions {
  scrollArea: Ref<HTMLElement | null>;
  pageNumber: Ref<number>;
  resolvedPageCount: Ref<number>;
  onPageEmit: (page: number) => void;
}

export function usePreviewViewport(options: UsePreviewViewportOptions) {
  const { scrollArea, pageNumber, resolvedPageCount, onPageEmit } = options;
  const containerVisible = ref(false);
  const width = ref(0);
  const railWidth = ref<number>();
  const zoom = ref(1);

  const {
    visiblePages,
    elements: pageSlots,
    setSlotElement: setPageSlot,
    resetVisiblePages,
  } = useVisiblePagesObserver<HTMLElement>(scrollArea, {
    rootMargin: "800px 0px",
    datasetKey: "pageNumber",
  });

  let lastEmittedPage: number | undefined;
  let suppressScrollSyncUntil = 0;
  let scrollRaf = 0;
  let railTransitionUntil = 0;

  function markRailTransition() {
    railTransitionUntil =
      typeof window !== "undefined" &&
      window.matchMedia("(width > 960px)").matches &&
      !window.matchMedia("(prefers-reduced-motion: reduce)").matches
        ? performance.now() + 290
        : 0;
  }

  function isPageVisible(targetPage: number): boolean {
    if (!containerVisible.value) return false;
    if (visiblePages.value.has(targetPage)) return true;
    // 始终保留当前页及其紧邻前后页处于可渲染状态，避免切页或初次加载时白屏。
    return Math.abs(targetPage - pageNumber.value) <= 1;
  }

  function scrollToPage(targetPage: number): void {
    const container = scrollArea.value;
    const slot = pageSlots.get(targetPage);
    if (!container || !slot) return;
    const top = Math.max(0, slot.offsetTop - 14);
    suppressScrollSyncUntil = performance.now() + 140;
    container.scrollTo({ top, behavior: "instant" });
  }

  function syncActivePageFromScroll(): void {
    const container = scrollArea.value;
    if (!container || pageSlots.size === 0) return;
    if (performance.now() < suppressScrollSyncUntil) return;

    const containerRect = container.getBoundingClientRect();
    let bestPage = pageNumber.value;
    let bestVisibleHeight = -1;

    for (const [num, slot] of pageSlots.entries()) {
      const rect = slot.getBoundingClientRect();
      const visibleTop = Math.max(rect.top, containerRect.top);
      const visibleBottom = Math.min(rect.bottom, containerRect.bottom);
      const visibleHeight = Math.max(0, visibleBottom - visibleTop);
      if (visibleHeight > bestVisibleHeight) {
        bestVisibleHeight = visibleHeight;
        bestPage = num;
      }
    }

    if (bestVisibleHeight > 0 && bestPage !== pageNumber.value) {
      lastEmittedPage = bestPage;
      onPageEmit(bestPage);
    }
  }

  function jumpToPage(targetPage: number): void {
    if (targetPage < 1 || targetPage > resolvedPageCount.value) return;
    if (targetPage === pageNumber.value) {
      scrollToPage(targetPage);
      return;
    }
    lastEmittedPage = undefined;
    onPageEmit(targetPage);
  }

  function emitPickedPage(targetPage: number): void {
    if (targetPage !== pageNumber.value) {
      lastEmittedPage = targetPage;
      onPageEmit(targetPage);
    }
  }

  function resetScrollState(): void {
    resetVisiblePages();
    lastEmittedPage = undefined;
  }

  watch(
    scrollArea,
    (element, _, onCleanup) => {
      if (!element) return;
      let resizeTimer = 0;
      const resize = new ResizeObserver(([entry]) => {
        const nextWidth = entry?.contentRect.width ?? 0;
        if (resizeTimer) {
          window.clearTimeout(resizeTimer);
          resizeTimer = 0;
        }
        if (width.value === 0 || nextWidth === 0) {
          railWidth.value = undefined;
          width.value = nextWidth;
          return;
        }
        const remaining = railTransitionUntil - performance.now();
        if (remaining > 0) railWidth.value = nextWidth;
        const delay = remaining > 0 ? remaining : 80;
        resizeTimer = window.setTimeout(() => {
          resizeTimer = 0;
          if (railWidth.value !== undefined) railWidth.value = nextWidth;
          width.value = nextWidth;
        }, delay);
      });
      resize.observe(element);

      const visibility = new IntersectionObserver(([entry]) => {
        containerVisible.value = entry?.isIntersecting ?? false;
      });
      visibility.observe(element);

      const handleScroll = () => {
        if (scrollRaf) return;
        scrollRaf = window.requestAnimationFrame(() => {
          scrollRaf = 0;
          syncActivePageFromScroll();
        });
      };
      element.addEventListener("scroll", handleScroll, { passive: true });

      let wheelDelta = 0;
      const handleWheel = (event: WheelEvent) => {
        if (!event.ctrlKey && !event.metaKey) return;
        event.preventDefault();
        if (event.deltaY === 0) return;
        const delta = normalizeWheelDeltaY(event.deltaY, event.deltaMode);
        if (wheelDelta !== 0 && Math.sign(wheelDelta) !== Math.sign(delta)) {
          wheelDelta = 0;
        }
        wheelDelta += delta;
        if (Math.abs(wheelDelta) < WHEEL_ZOOM_THRESHOLD) return;
        const direction = wheelDelta < 0 ? 1 : -1;
        wheelDelta = 0;
        zoom.value = stepZoom(zoom.value, direction);
      };
      element.addEventListener("wheel", handleWheel, { passive: false });

      onCleanup(() => {
        if (resizeTimer) {
          window.clearTimeout(resizeTimer);
          resizeTimer = 0;
        }
        resize.disconnect();
        visibility.disconnect();
        element.removeEventListener("scroll", handleScroll);
        element.removeEventListener("wheel", handleWheel);
        if (scrollRaf) {
          window.cancelAnimationFrame(scrollRaf);
          scrollRaf = 0;
        }
      });
    },
    { flush: "post" },
  );

  watch(pageNumber, (nextPage) => {
    if (nextPage === lastEmittedPage) {
      lastEmittedPage = undefined;
      return;
    }
    void nextTick(() => scrollToPage(nextPage));
  });

  onBeforeUnmount(() => {
    if (scrollRaf) {
      window.cancelAnimationFrame(scrollRaf);
      scrollRaf = 0;
    }
  });

  return {
    width,
    railWidth,
    zoom,
    setPageSlot,
    isPageVisible,
    scrollToPage,
    jumpToPage,
    emitPickedPage,
    markRailTransition,
    resetScrollState,
  };
}
