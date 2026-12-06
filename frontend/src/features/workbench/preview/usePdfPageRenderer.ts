import { onBeforeUnmount, ref, shallowRef, watch, type Ref } from "vue";
import {
  loadPdfModule,
  releaseCanvas,
  renderPageToCanvas,
  type PdfDocument,
  type Viewport,
} from "@/lib/pdfjs";
import { collectXfaPageFieldMap, type XfaCanvasFieldInfo } from "../xfaLocate";
import { GUIDE_GUTTER } from "./pdfCoords";

export interface UsePdfPageRendererOptions {
  pdfDocument: Ref<PdfDocument>;
  pageNumber: Ref<number>;
  zoom: Ref<number>;
  availableWidth: Ref<number>;
  visible: Ref<boolean>;
  showGuides: Ref<boolean>;
  railResizeVersion: Ref<number>;
  paper: Ref<HTMLElement | null>;
  onViewport: (payload: {
    pageNumber: number;
    viewport: Viewport | undefined;
    ready: boolean;
  }) => void;
  onBeforeRender?: () => void;
}

export function usePdfPageRenderer(options: UsePdfPageRendererOptions) {
  const viewport = shallowRef<Viewport>();
  const pageReady = ref(false);
  const renderError = ref("");
  let xfaFieldMap = new Map<string, XfaCanvasFieldInfo>();
  let displayedCanvas: HTMLCanvasElement | undefined;
  let clearCrossfade: (() => void) | undefined;

  function replacePage(
    target: HTMLElement,
    layers: HTMLElement[] = [],
    fade?: { previous: Viewport; next: Viewport },
  ) {
    clearCrossfade?.();
    const previousLayer = target.firstElementChild;
    const previousCanvas = displayedCanvas;
    target.replaceChildren(...layers);
    displayedCanvas = undefined;

    if (!fade || !(previousLayer instanceof HTMLElement)) {
      if (previousCanvas) releaseCanvas(previousCanvas);
      return;
    }

    // 静态对齐旧图层，动画只改变透明度。
    const outgoing = window.document.createElement("div");
    outgoing.className =
      "pointer-events-none absolute inset-0 motion-safe:animate-out motion-safe:fade-out-0 motion-safe:duration-150 motion-safe:ease-out";
    outgoing.inert = true;
    outgoing.setAttribute("aria-hidden", "true");
    previousLayer.style.width = `${fade.previous.width}px`;
    previousLayer.style.height = `${fade.previous.height}px`;
    previousLayer.style.transformOrigin = "top left";
    previousLayer.style.transform = `scale(${fade.next.width / fade.previous.width})`;
    outgoing.append(previousLayer);
    target.append(outgoing);

    const cleanup = () => {
      if (clearCrossfade !== cleanup) return;
      clearCrossfade = undefined;
      outgoing.remove();
      if (previousCanvas) releaseCanvas(previousCanvas);
    };
    clearCrossfade = cleanup;
    void Promise.allSettled(outgoing.getAnimations().map((animation) => animation.finished)).then(
      cleanup,
    );
  }

  onBeforeUnmount(() => {
    clearCrossfade?.();
    if (displayedCanvas) releaseCanvas(displayedCanvas);
    displayedCanvas = undefined;
  });

  watch(
    [
      options.pdfDocument,
      options.pageNumber,
      options.zoom,
      options.availableWidth,
      options.paper,
      options.visible,
      options.showGuides,
      options.railResizeVersion,
    ],
    (
      [document, pageNumber, magnification, availableWidth, target, visible, guides, railVersion],
      [prevDoc, prevPage, prevZoom, prevWidth, previousTarget, , prevGuides, prevRailVersion],
      onCleanup,
    ) => {
      renderError.value = "";
      pageReady.value = false;
      options.onBeforeRender?.();

      if (document !== prevDoc || pageNumber !== prevPage || target !== previousTarget) {
        if (previousTarget) replacePage(previousTarget);
        xfaFieldMap.clear();
        viewport.value = undefined;
      }

      const usableWidth = availableWidth - (guides ? GUIDE_GUTTER * 2 : 0);
      if (!document || !target || !visible || usableWidth <= 0) {
        xfaFieldMap.clear();
        if (target) replacePage(target);
        if (magnification !== prevZoom || availableWidth !== prevWidth || guides !== prevGuides) {
          viewport.value = undefined;
        }
        options.onViewport({ pageNumber, viewport: viewport.value, ready: false });
        return;
      }
      if (pageNumber < 1 || pageNumber > document.numPages) return;
      options.onViewport({ pageNumber, viewport: viewport.value, ready: false });
      const previousViewport = viewport.value;

      let cancelled = false;
      let cancelRender: (() => void) | undefined;
      let cancelText: (() => void) | undefined;
      let canvas: HTMLCanvasElement | undefined;
      let published = false;
      onCleanup(() => {
        cancelled = true;
        cancelText?.();
        cancelRender?.();
      });

      void (async () => {
        let page: Awaited<ReturnType<PdfDocument["getPage"]>> | undefined;
        try {
          const pdf = await loadPdfModule();
          if (cancelled) return;
          page = await document.getPage(pageNumber);
          if (cancelled) return;
          const initial = page.getViewport({ scale: 1 });
          const maxDimension = Math.max(initial.width, initial.height);
          const scale = (usableWidth / initial.width) * magnification;
          const view = page.getViewport({ scale: Math.min(scale, 6400 / maxDimension) });
          if (
            !Number.isFinite(view.width) ||
            !Number.isFinite(view.height) ||
            view.width < 1 ||
            view.height < 1
          ) {
            throw new Error("Invalid page size");
          }
          const fade =
            railVersion !== prevRailVersion &&
            previousViewport &&
            view.width !== previousViewport.width
              ? { previous: previousViewport, next: view }
              : undefined;

          if (document.isPureXfa) {
            const xfaHtml = await page.getXfa();
            if (cancelled) return;
            if (!xfaHtml) throw new Error("Missing XFA page layout");

            const layer = window.document.createElement("div");
            const fields = window.document.createElement("fieldset");
            fields.disabled = true;
            fields.className = "xfa-preview";
            fields.setAttribute("aria-label", "动态 XFA 表单（只读）");
            fields.append(layer);
            pdf.XfaLayer.render({ div: layer, xfaHtml, viewport: view.clone({ dontFlip: true }) });
            xfaFieldMap = collectXfaPageFieldMap(xfaHtml);
            replacePage(target, [fields], fade);
            viewport.value = view;
            pageReady.value = true;
            options.onViewport({ pageNumber, viewport: view, ready: true });
            return;
          }

          canvas = window.document.createElement("canvas");
          canvas.setAttribute("aria-hidden", "true");
          const text = window.document.createElement("div");
          text.className = "pdf-text";

          const ratio = Math.min(
            window.devicePixelRatio || 1,
            3,
            Math.sqrt(6_000_000 / (view.width * view.height)),
            8192 / Math.max(view.width, view.height),
          );
          text.style.setProperty("--total-scale-factor", String(view.scale * view.userUnit));
          text.style.setProperty("--scale-round-x", "1px");
          text.style.setProperty("--scale-round-y", "1px");
          const render = renderPageToCanvas(pdf, page, {
            canvas,
            viewport: view,
            pixelRatio: ratio,
          });
          cancelRender = () => render.cancel();
          await render.promise;
          cancelRender = undefined;
          if (cancelled) return;
          // 保留旧画布，等新画布完成后一次替换，避免调整宽度时闪白。
          replacePage(target, [canvas, text], fade);
          displayedCanvas = canvas;
          published = true;
          viewport.value = view;
          pageReady.value = true;
          options.onViewport({ pageNumber, viewport: view, ready: true });

          const layer = new pdf.TextLayer({
            container: text,
            viewport: view,
            textContentSource: page.streamTextContent(),
          });
          cancelText = () => layer.cancel();
          await layer.render().catch(() => {
            text.replaceChildren();
          });
          cancelText = undefined;
        } catch (error) {
          if (!cancelled) {
            if (import.meta.env.DEV) {
              console.error(
                document.isPureXfa
                  ? "[PdfPageView] XFA render failed"
                  : "[PdfPageView] render failed",
                error,
              );
            }
            pageReady.value = false;
            renderError.value = document.isPureXfa ? "此动态 XFA 页面无法预览。" : "此页无法预览。";
            options.onViewport({ pageNumber, viewport: viewport.value, ready: false });
          }
        } finally {
          if (canvas && !published) releaseCanvas(canvas);
          page?.cleanup();
        }
      })();
    },
    { flush: "post" },
  );

  function getXfaFieldInfo(elementId: string) {
    return xfaFieldMap.get(elementId);
  }

  return {
    viewport,
    pageReady,
    renderError,
    getXfaFieldInfo,
  };
}
