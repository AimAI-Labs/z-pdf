import { nextTick, onBeforeUnmount, ref, watch, type Ref } from "vue";
import { WHEEL_ZOOM_THRESHOLD, normalizeWheelDeltaY, stepZoom } from "../previewZoom";
import { GUIDE_GUTTER } from "./pdfCoords";
import { useVisiblePagesObserver } from "./useVisiblePagesObserver";

const RAIL_WIDTH = 156;
const RAIL_DURATION = 260;
const RAIL_EASING = "cubic-bezier(0.22, 1, 0.36, 1)";

interface ActiveRailTransition {
  originX: string;
  originY: number;
  baseWideWidth: number;
  baseNarrowWidth: number;
  renderedIsNarrow: boolean;
  hasHorizontalOverflow: boolean;
  prevScrollLeft: number;
  actualScrollLeft: number;
  anchorPage: number;
  anchorRatio?: number;
  anchorTopOffset?: number;
}

export interface UsePreviewViewportOptions {
  scrollArea: Ref<HTMLElement | null>;
  pagesArea: Ref<HTMLElement | null>;
  pageNumber: Ref<number>;
  resolvedPageCount: Ref<number>;
  showGuides: Ref<boolean>;
  initialRailOpen: boolean;
  onPageEmit: (page: number) => void;
}

function getContentWidth(el: HTMLElement): number {
  const style = window.getComputedStyle(el);
  const padLeft = Number.parseFloat(style.paddingLeft) || 0;
  const padRight = Number.parseFloat(style.paddingRight) || 0;
  return Math.max(0, el.clientWidth - padLeft - padRight);
}

export function usePreviewViewport(options: UsePreviewViewportOptions) {
  const {
    scrollArea,
    pagesArea,
    pageNumber,
    resolvedPageCount,
    showGuides,
    initialRailOpen,
    onPageEmit,
  } = options;
  const containerVisible = ref(false);
  const width = ref(0);
  const zoom = ref(1);
  const stageInsetOpen = ref(initialRailOpen);
  const railAnimating = ref(false);
  const railClipX = ref(false);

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
  let railTransitionToken = 0;
  let railAnimation: Animation | undefined;
  let activeRailTransition: ActiveRailTransition | undefined;

  function clearRailAnimationState(): void {
    railTransitionToken += 1;
    railAnimation?.cancel();
    railAnimation = undefined;
    const pagesEl = pagesArea.value;
    if (pagesEl) {
      pagesEl.style.transformOrigin = "";
      pagesEl.style.willChange = "";
    }
    activeRailTransition = undefined;
    railAnimating.value = false;
    railClipX.value = false;
  }

  function resolveAnchorPage(): number {
    if (pageSlots.has(pageNumber.value)) return pageNumber.value;
    for (const num of pageSlots.keys()) {
      return num;
    }
    return pageNumber.value;
  }

  async function syncRailLayout(nextOpen: boolean, animate: boolean): Promise<void> {
    const token = ++railTransitionToken;
    const container = scrollArea.value;
    const pagesEl = pagesArea.value;
    const isDesktop =
      typeof window !== "undefined" && window.matchMedia("(min-width: 961px)").matches;
    const prefersReduced =
      typeof window !== "undefined" &&
      window.matchMedia("(prefers-reduced-motion: reduce)").matches;

    if (!animate || !isDesktop || prefersReduced || !container || !pagesEl || width.value <= 0) {
      railAnimation?.cancel();
      railAnimation = undefined;
      if (pagesEl) {
        pagesEl.style.transformOrigin = "";
        pagesEl.style.willChange = "";
      }
      activeRailTransition = undefined;
      railAnimating.value = false;
      railClipX.value = false;
      stageInsetOpen.value = nextOpen;
      if (container) {
        await nextTick();
        if (token !== railTransitionToken) return;
        const nextW = getContentWidth(container);
        if (nextW > 0 && Math.abs(nextW - width.value) > 0.5) {
          width.value = nextW;
        }
      }
      return;
    }

    let ctx: ActiveRailTransition;
    let startTx: number;
    let startScale: number;

    if (railAnimation && activeRailTransition) {
      const transform = window.getComputedStyle(pagesEl).transform;
      if (transform && transform !== "none") {
        const matrix = new DOMMatrix(transform);
        startTx = matrix.e;
        startScale = matrix.a;
      } else {
        startTx = 0;
        startScale = 1;
      }
      railAnimation.cancel();
      railAnimation = undefined;
      ctx = activeRailTransition;
    } else {
      const currentContentWidth = getContentWidth(container);
      const wasNarrow = stageInsetOpen.value;
      const baseWideWidth = wasNarrow ? currentContentWidth + RAIL_WIDTH : currentContentWidth;
      const baseNarrowWidth = Math.max(1, baseWideWidth - RAIL_WIDTH);
      const hasHorizontalOverflow = container.scrollWidth > container.clientWidth + 1;
      const prevScrollLeft = container.scrollLeft;
      const originY = container.scrollTop;
      const anchorPage = resolveAnchorPage();
      const anchorSlot = pageSlots.get(anchorPage);
      let anchorRatio: number | undefined;
      let anchorTopOffset: number | undefined;
      if (anchorSlot && anchorSlot.offsetHeight > 0) {
        if (originY >= anchorSlot.offsetTop) {
          anchorRatio = (originY - anchorSlot.offsetTop) / anchorSlot.offsetHeight;
        } else {
          anchorTopOffset = originY - anchorSlot.offsetTop;
        }
      }

      if (wasNarrow && !nextOpen) {
        stageInsetOpen.value = false;
        await nextTick();
        if (token !== railTransitionToken) return;
        const actualScrollLeft = container.scrollLeft;
        const originX = hasHorizontalOverflow ? `${prevScrollLeft}px` : "50%";
        startTx = hasHorizontalOverflow
          ? RAIL_WIDTH - (prevScrollLeft - actualScrollLeft)
          : RAIL_WIDTH / 2;
        startScale = 1;
        ctx = {
          originX,
          originY,
          baseWideWidth,
          baseNarrowWidth,
          renderedIsNarrow: true,
          hasHorizontalOverflow,
          prevScrollLeft,
          actualScrollLeft,
          anchorPage,
          anchorRatio,
          anchorTopOffset,
        };
      } else {
        await nextTick();
        if (token !== railTransitionToken) return;
        const actualScrollLeft = prevScrollLeft;
        const originX = hasHorizontalOverflow ? `${prevScrollLeft}px` : "50%";
        startTx = 0;
        startScale = 1;
        ctx = {
          originX,
          originY,
          baseWideWidth,
          baseNarrowWidth,
          renderedIsNarrow: wasNarrow,
          hasHorizontalOverflow,
          prevScrollLeft,
          actualScrollLeft,
          anchorPage,
          anchorRatio,
          anchorTopOffset,
        };
      }
      activeRailTransition = ctx;
    }

    const gutters = showGuides.value ? GUIDE_GUTTER * 2 : 0;
    const frameW = (contentW: number) => Math.max(1, contentW - gutters) * zoom.value + gutters;
    const targetIsNarrow = nextOpen;
    const fromW = ctx.renderedIsNarrow ? ctx.baseNarrowWidth : ctx.baseWideWidth;
    const toW = targetIsNarrow ? ctx.baseNarrowWidth : ctx.baseWideWidth;
    const endScale =
      targetIsNarrow === ctx.renderedIsNarrow ? 1 : frameW(toW) / Math.max(1, frameW(fromW));
    const clampedLeft = ctx.prevScrollLeft - ctx.actualScrollLeft;
    const endTx = ctx.hasHorizontalOverflow
      ? targetIsNarrow
        ? RAIL_WIDTH - clampedLeft
        : -clampedLeft
      : targetIsNarrow
        ? RAIL_WIDTH / 2
        : 0;

    railAnimating.value = true;
    railClipX.value = !ctx.hasHorizontalOverflow;
    pagesEl.style.transformOrigin = `${ctx.originX} ${ctx.originY}px`;
    pagesEl.style.willChange = "transform";
    const anim = pagesEl.animate(
      [
        { transform: `translate3d(${startTx}px, 0, 0) scale(${startScale})` },
        { transform: `translate3d(${endTx}px, 0, 0) scale(${endScale})` },
      ],
      {
        duration: RAIL_DURATION,
        easing: RAIL_EASING,
        fill: "forwards",
      },
    );
    railAnimation = anim;

    await anim.finished.catch(() => undefined);
    if (token !== railTransitionToken) return;

    stageInsetOpen.value = nextOpen;
    await nextTick();
    if (token !== railTransitionToken) return;

    const finalWidth = getContentWidth(container);
    if (finalWidth > 0 && Math.abs(finalWidth - width.value) > 0.5) {
      width.value = finalWidth;
      await nextTick();
      if (token !== railTransitionToken) return;
    }

    anim.cancel();
    railAnimation = undefined;
    pagesEl.style.transformOrigin = "";
    pagesEl.style.willChange = "";

    if (targetIsNarrow !== ctx.renderedIsNarrow) {
      if (ctx.originY > 0) {
        const slot = pageSlots.get(ctx.anchorPage);
        if (slot) {
          const top =
            ctx.anchorRatio !== undefined
              ? slot.offsetTop + ctx.anchorRatio * slot.offsetHeight
              : slot.offsetTop + (ctx.anchorTopOffset ?? 0);
          suppressScrollSyncUntil = performance.now() + 140;
          container.scrollTop = Math.max(0, Math.round(top));
        }
      }
      if (ctx.hasHorizontalOverflow) {
        container.scrollLeft = Math.max(0, Math.round(ctx.prevScrollLeft * endScale));
      }
    }

    railAnimating.value = false;
    railClipX.value = false;
    activeRailTransition = undefined;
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
    clearRailAnimationState();
    resetVisiblePages();
    lastEmittedPage = undefined;
  }

  watch(
    scrollArea,
    (element, _, onCleanup) => {
      if (!element) return;
      let resizeTimer = 0;
      const resize = new ResizeObserver(([entry]) => {
        if (railAnimating.value) {
          if (resizeTimer) {
            window.clearTimeout(resizeTimer);
            resizeTimer = 0;
          }
          return;
        }
        const nextWidth = entry?.contentRect.width ?? 0;
        if (resizeTimer) {
          window.clearTimeout(resizeTimer);
          resizeTimer = 0;
        }
        if (width.value === 0 || nextWidth === 0) {
          width.value = nextWidth;
          return;
        }
        resizeTimer = window.setTimeout(() => {
          resizeTimer = 0;
          width.value = nextWidth;
        }, 80);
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
    clearRailAnimationState();
    if (scrollRaf) {
      window.cancelAnimationFrame(scrollRaf);
      scrollRaf = 0;
    }
  });

  return {
    width,
    zoom,
    stageInsetOpen,
    railAnimating,
    railClipX,
    setPageSlot,
    isPageVisible,
    scrollToPage,
    jumpToPage,
    emitPickedPage,
    syncRailLayout,
    resetScrollState,
  };
}
