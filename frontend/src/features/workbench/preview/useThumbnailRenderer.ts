import {
  nextTick,
  onBeforeUnmount,
  ref,
  shallowRef,
  triggerRef,
  watch,
  type ComponentPublicInstance,
  type Ref,
} from "vue";
import {
  loadPdfModule,
  releaseCanvas,
  renderPageToCanvas,
  type PdfDocument,
  type PdfPage,
  type RenderTask,
} from "@/lib/pdfjs";
import { useVisiblePagesObserver } from "./useVisiblePagesObserver";

export const THUMB_WIDTH = 104;
const MAX_RENDERED_THUMBS = 60;

export interface UseThumbnailRendererOptions {
  railScroll: Ref<HTMLElement | null>;
  pdfDocument: Ref<PdfDocument | undefined>;
  activePage: Ref<number>;
  open: Ref<boolean>;
  deferRender: Ref<boolean>;
}

export function useThumbnailRenderer(options: UseThumbnailRendererOptions) {
  const pageHeights = shallowRef(new Map<number, number>());
  const fallbackAspectRatio = ref(1.414);

  const paperHosts = new Map<number, HTMLElement>();
  const renderedCanvases = new Map<number, HTMLCanvasElement>();
  const stalePages = new Set<number>();
  const queuedErrors = new Set<number>();

  let renderToken = 0;
  let rendering = false;
  let activeTask: RenderTask | undefined;

  const {
    visiblePages,
    elements: itemButtons,
    setSlotElement: setItemButton,
  } = useVisiblePagesObserver<HTMLButtonElement>(options.railScroll, {
    rootMargin: "320px 0px",
    datasetKey: "thumbPage",
    onChange: () => {
      void pumpRenderQueue();
    },
  });

  function thumbHeight(pageNumber: number): number {
    return (
      pageHeights.value.get(pageNumber) ??
      Math.max(80, Math.round(THUMB_WIDTH * fallbackAspectRatio.value))
    );
  }

  function setPaperHost(pageNumber: number, el: Element | ComponentPublicInstance | null): void {
    if (el instanceof HTMLElement) {
      paperHosts.set(pageNumber, el);
      const existing = renderedCanvases.get(pageNumber);
      if (existing && existing.parentElement !== el) {
        el.replaceChildren(existing);
      }
    } else {
      paperHosts.delete(pageNumber);
    }
  }

  function disposeThumbCanvas(canvas: HTMLCanvasElement): void {
    releaseCanvas(canvas);
    canvas.remove();
  }

  function pauseRenderQueue(): void {
    renderToken += 1;
    activeTask?.cancel();
    activeTask = undefined;
    rendering = false;
  }

  function clearRenderedThumbs(): void {
    pauseRenderQueue();
    for (const canvas of renderedCanvases.values()) {
      disposeThumbCanvas(canvas);
    }
    renderedCanvases.clear();
    stalePages.clear();
    for (const host of paperHosts.values()) {
      host.replaceChildren();
    }
    queuedErrors.clear();
  }

  function evictExcessThumbs(): void {
    while (renderedCanvases.size > MAX_RENDERED_THUMBS) {
      let victim: number | undefined;
      let maxDistance = -1;
      for (const pageNum of renderedCanvases.keys()) {
        if (visiblePages.value.has(pageNum)) continue;
        const distance = Math.abs(pageNum - options.activePage.value);
        if (distance > maxDistance) {
          maxDistance = distance;
          victim = pageNum;
        }
      }
      if (victim === undefined) break;
      const canvas = renderedCanvases.get(victim);
      renderedCanvases.delete(victim);
      if (canvas) disposeThumbCanvas(canvas);
      paperHosts.get(victim)?.replaceChildren();
    }
  }

  function pickNextPage(): number | undefined {
    let bestPage: number | undefined;
    let bestDistance = Number.POSITIVE_INFINITY;
    for (const pageNum of visiblePages.value) {
      if (
        (renderedCanvases.has(pageNum) && !stalePages.has(pageNum)) ||
        queuedErrors.has(pageNum)
      ) {
        continue;
      }
      if (!paperHosts.has(pageNum)) continue;
      const distance = Math.abs(pageNum - options.activePage.value);
      if (distance < bestDistance) {
        bestDistance = distance;
        bestPage = pageNum;
      }
    }
    return bestPage;
  }

  function scrollActiveThumbIntoView(pageNum: number): void {
    const container = options.railScroll.value;
    const button = itemButtons.get(pageNum);
    if (!container || !button) return;
    const containerRect = container.getBoundingClientRect();
    const buttonRect = button.getBoundingClientRect();
    if (buttonRect.top < containerRect.top) {
      container.scrollTop += buttonRect.top - containerRect.top - 12;
    } else if (buttonRect.bottom > containerRect.bottom) {
      container.scrollTop += buttonRect.bottom - containerRect.bottom + 12;
    }
  }

  async function pumpRenderQueue(): Promise<void> {
    if (rendering || !options.open.value || options.deferRender.value) return;
    const doc = options.pdfDocument.value;
    if (!doc || doc.isPureXfa) return;

    rendering = true;
    const token = renderToken;

    try {
      const pdf = await loadPdfModule();
      while (token === renderToken && options.open.value && options.pdfDocument.value === doc) {
        const nextPage = pickNextPage();
        if (nextPage === undefined) break;
        const host = paperHosts.get(nextPage);
        if (!host) continue;

        let canvas: HTMLCanvasElement | undefined;
        let page: PdfPage | undefined;
        try {
          page = await doc.getPage(nextPage);
          if (token !== renderToken || !options.open.value || options.pdfDocument.value !== doc) {
            break;
          }

          const initial = page.getViewport({ scale: 1 });
          if (!Number.isFinite(initial.width) || initial.width <= 0) {
            queuedErrors.add(nextPage);
            continue;
          }

          const scale = THUMB_WIDTH / initial.width;
          const view = page.getViewport({ scale });
          if (
            !Number.isFinite(view.width) ||
            !Number.isFinite(view.height) ||
            view.width <= 0 ||
            view.height <= 0
          ) {
            queuedErrors.add(nextPage);
            continue;
          }

          const roundedHeight = Math.max(1, Math.round(view.height));
          if (pageHeights.value.get(nextPage) !== roundedHeight) {
            pageHeights.value.set(nextPage, roundedHeight);
            triggerRef(pageHeights);
          }
          if (nextPage === 1 || pageHeights.value.size === 1) {
            fallbackAspectRatio.value = view.height / view.width;
          }

          const dpr = Math.min(window.devicePixelRatio || 1, 2);
          canvas = window.document.createElement("canvas");
          canvas.setAttribute("aria-hidden", "true");

          const render = renderPageToCanvas(pdf, page, {
            canvas,
            viewport: view,
            pixelRatio: dpr,
          });
          activeTask = render;
          await render.promise;
          activeTask = undefined;

          if (token !== renderToken || !options.open.value || options.pdfDocument.value !== doc) {
            disposeThumbCanvas(canvas);
            break;
          }

          const currentHost = paperHosts.get(nextPage);
          if (!currentHost) {
            disposeThumbCanvas(canvas);
            continue;
          }
          const previousCanvas = renderedCanvases.get(nextPage);
          currentHost.replaceChildren(canvas);
          if (previousCanvas && previousCanvas !== canvas) {
            releaseCanvas(previousCanvas);
          }
          renderedCanvases.set(nextPage, canvas);
          stalePages.delete(nextPage);
          evictExcessThumbs();
        } catch {
          activeTask = undefined;
          if (canvas) disposeThumbCanvas(canvas);
          if (token === renderToken && options.open.value && options.pdfDocument.value === doc) {
            queuedErrors.add(nextPage);
          }
        } finally {
          page?.cleanup();
        }
      }
    } finally {
      activeTask = undefined;
      if (token === renderToken) {
        rendering = false;
        if (options.open.value && pickNextPage() !== undefined) {
          void pumpRenderQueue();
        }
      }
    }
  }

  watch(options.pdfDocument, (nextDoc, prevDoc) => {
    if (!nextDoc || !prevDoc || nextDoc.isPureXfa || prevDoc.isPureXfa) {
      clearRenderedThumbs();
      pageHeights.value = new Map();
      fallbackAspectRatio.value = 1.414;
      if (options.open.value) {
        void nextTick(() => pumpRenderQueue());
      }
      return;
    }

    pauseRenderQueue();
    queuedErrors.clear();
    stalePages.clear();

    let trimmedHeights = false;
    for (const pageNum of renderedCanvases.keys()) {
      if (pageNum > nextDoc.numPages) {
        const canvas = renderedCanvases.get(pageNum);
        renderedCanvases.delete(pageNum);
        if (canvas) disposeThumbCanvas(canvas);
        paperHosts.get(pageNum)?.replaceChildren();
      } else {
        stalePages.add(pageNum);
      }
    }
    for (const pageNum of pageHeights.value.keys()) {
      if (pageNum > nextDoc.numPages) {
        pageHeights.value.delete(pageNum);
        trimmedHeights = true;
      }
    }
    if (trimmedHeights) {
      triggerRef(pageHeights);
    }

    if (options.open.value) {
      void nextTick(() => pumpRenderQueue());
    }
  });

  watch(options.open, (isOpen) => {
    if (!isOpen) {
      pauseRenderQueue();
      return;
    }
    void nextTick(() => {
      scrollActiveThumbIntoView(options.activePage.value);
      void pumpRenderQueue();
    });
  });

  watch(options.deferRender, (deferred) => {
    if (!deferred && options.open.value) {
      void pumpRenderQueue();
    }
  });

  watch(options.activePage, (pageNum) => {
    if (!options.open.value) return;
    void nextTick(() => {
      scrollActiveThumbIntoView(pageNum);
    });
  });

  onBeforeUnmount(() => {
    clearRenderedThumbs();
    paperHosts.clear();
  });

  return {
    thumbHeight,
    setItemButton,
    setPaperHost,
  };
}
