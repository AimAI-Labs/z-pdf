import { computed, onBeforeUnmount, ref, shallowRef, watch, type Ref } from "vue";
import {
  loadPdfModule,
  releaseCanvas,
  renderPageToCanvas,
  type PdfDocument,
  type PdfOptionalContentConfig,
  type PdfTextItem,
  type Viewport,
} from "@/lib/pdfjs";
import { collectXfaPageFieldMap, type XfaCanvasFieldInfo } from "../xfaLocate";
import type { DocumentSlideState } from "./previewContext";
import { pageContentWidth, previewViewportScale } from "./previewPageGeometry";

export interface UsePdfPageRendererOptions {
  pdfDocument: Ref<PdfDocument>;
  pageNumber: Ref<number>;
  zoom: Ref<number>;
  availableWidth: Ref<number>;
  visible: Ref<boolean>;
  showGuides: Ref<boolean>;
  paper: Ref<HTMLElement | null>;
  ocgVisibility?: Ref<ReadonlyMap<string, boolean> | undefined>;
  documentSlide?: Ref<DocumentSlideState>;
  onViewport: (payload: {
    pageNumber: number;
    viewport: Viewport | undefined;
    ready: boolean;
  }) => void;
  onBeforeRender?: () => void;
  /** 文本编辑开启时，额外提取本页文本项并换算成 PDF 用户空间的块。 */
  textEditEnabled?: Ref<boolean>;
  onTextBlocks?: (
    pageNumber: number,
    items: readonly PdfTextItem[],
    baseViewport?: Viewport,
  ) => void;
}

export function usePdfPageRenderer(options: UsePdfPageRendererOptions) {
  const viewport = shallowRef<Viewport>();
  const pageReady = ref(false);
  const renderError = ref("");
  let xfaFieldMap = new Map<string, XfaCanvasFieldInfo>();
  // 统一成必然存在的 ref，避免可选依赖让 watch 的解构类型退化为联合类型。
  const textEditEnabled = computed(() => options.textEditEnabled?.value === true);
  const ocgVisibility = computed(() => options.ocgVisibility?.value);
  let displayedCanvas: HTMLCanvasElement | undefined;
  let exitingCanvas: HTMLCanvasElement | undefined;
  let activeSlideAnimations: Animation[] = [];
  let lastAnimatedSlideToken = 0;
  let cachedTextContent:
    | { doc: PdfDocument; pageNumber: number; items: readonly PdfTextItem[] }
    | undefined;

  function cleanupSlideTransition() {
    for (const animation of activeSlideAnimations) {
      animation.cancel();
    }
    activeSlideAnimations = [];
    if (exitingCanvas) {
      exitingCanvas.remove();
      releaseCanvas(exitingCanvas);
      exitingCanvas = undefined;
    }
  }

  // 宽度或缩放刚变化、高清画布尚在重绘时，先以目标缩放推算实时视口，保证标尺与叠层立即对齐。
  const displayViewport = computed(() => {
    const view = viewport.value;
    if (!view) return undefined;
    const usableWidth = pageContentWidth(options.availableWidth.value, options.showGuides.value);
    if (usableWidth <= 0) return view;
    const nextScale = previewViewportScale(view, usableWidth, options.zoom.value);
    if (!Number.isFinite(nextScale) || nextScale <= 0) return view;
    if (Math.abs(nextScale - view.scale) <= 1e-4) return view;
    return view.clone({ scale: nextScale });
  });

  function replacePage(target: HTMLElement, ...layers: HTMLElement[]) {
    cleanupSlideTransition();
    target.replaceChildren(...layers);
    if (displayedCanvas) releaseCanvas(displayedCanvas);
    displayedCanvas = undefined;
  }

  onBeforeUnmount(() => {
    cleanupSlideTransition();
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
      ocgVisibility,
    ],
    (
      [document, pageNumber, magnification, availableWidth, target, visible, guides, ocgMap],
      [prevDoc, prevPage, prevZoom, prevWidth, previousTarget, , prevGuides],
      onCleanup,
    ) => {
      renderError.value = "";
      const usableWidth = pageContentWidth(availableWidth, guides);
      const preservePreviousCanvas = Boolean(
        displayedCanvas &&
        document &&
        target &&
        visible &&
        usableWidth > 0 &&
        pageNumber >= 1 &&
        pageNumber <= document.numPages &&
        pageNumber === prevPage &&
        target === previousTarget &&
        !document.isPureXfa,
      );

      if (preservePreviousCanvas) {
        xfaFieldMap.clear();
      } else {
        pageReady.value = false;
        options.onBeforeRender?.();

        if (document !== prevDoc || pageNumber !== prevPage || target !== previousTarget) {
          if (previousTarget) replacePage(previousTarget);
          xfaFieldMap.clear();
          viewport.value = undefined;
        }
      }

      if (!document || !target || !visible || usableWidth <= 0) {
        pageReady.value = false;
        xfaFieldMap.clear();
        if (target) replacePage(target);
        if (magnification !== prevZoom || availableWidth !== prevWidth || guides !== prevGuides) {
          viewport.value = undefined;
        }
        options.onViewport({ pageNumber, viewport: viewport.value, ready: false });
        return;
      }
      if (pageNumber < 1 || pageNumber > document.numPages) return;
      if (!preservePreviousCanvas) {
        options.onViewport({ pageNumber, viewport: viewport.value, ready: false });
      }

      const slideState = options.documentSlide?.value;
      let slideDirection: -1 | 0 | 1 = 0;
      if (
        preservePreviousCanvas &&
        document !== prevDoc &&
        slideState &&
        slideState.direction !== 0 &&
        slideState.token !== lastAnimatedSlideToken
      ) {
        slideDirection = slideState.direction;
        lastAnimatedSlideToken = slideState.token;
      }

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
          const view = page.getViewport({
            scale: previewViewportScale(initial, usableWidth, magnification),
          });
          if (
            !Number.isFinite(view.width) ||
            !Number.isFinite(view.height) ||
            view.width < 1 ||
            view.height < 1
          ) {
            throw new Error("Invalid page size");
          }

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
            replacePage(target, fields);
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
          let optionalContentConfigPromise: Promise<PdfOptionalContentConfig> | undefined;
          if (ocgMap && ocgMap.size > 0 && document.getOptionalContentConfig) {
            const config = await document.getOptionalContentConfig({ intent: "display" });
            if (cancelled) return;
            for (const [id, group] of config) {
              if (ocgMap.has(id)) {
                config.setVisibility(id, ocgMap.get(id), false);
              } else if (group.name && ocgMap.has(`name:${group.name}`)) {
                config.setVisibility(id, ocgMap.get(`name:${group.name}`), false);
              }
            }
            optionalContentConfigPromise = Promise.resolve(config);
          }

          const render = renderPageToCanvas(pdf, page, {
            canvas,
            viewport: view,
            pixelRatio: ratio,
            optionalContentConfigPromise,
          });
          cancelRender = () => render.cancel();
          await render.promise;
          cancelRender = undefined;
          if (cancelled) return;
          const prefersReducedMotion =
            typeof window !== "undefined" &&
            window.matchMedia?.("(prefers-reduced-motion: reduce)").matches === true;

          if (
            slideDirection !== 0 &&
            displayedCanvas &&
            !prefersReducedMotion &&
            typeof canvas.animate === "function"
          ) {
            cleanupSlideTransition();
            const prevCanvas = displayedCanvas;
            const nextCanvas = canvas;
            prevCanvas.style.position = "absolute";
            prevCanvas.style.inset = "0";
            prevCanvas.style.zIndex = "0";
            prevCanvas.style.pointerEvents = "none";
            prevCanvas.style.willChange = "transform, opacity";

            nextCanvas.style.position = "relative";
            nextCanvas.style.zIndex = "1";
            nextCanvas.style.willChange = "transform, opacity";

            target.replaceChildren(prevCanvas, nextCanvas, text);
            displayedCanvas = nextCanvas;
            exitingCanvas = prevCanvas;
            published = true;

            const easing = "cubic-bezier(0.22, 1, 0.36, 1)";
            const exitAnim = prevCanvas.animate(
              [
                { transform: "translate3d(0, 0, 0)", opacity: 1 },
                {
                  transform: `translate3d(${-slideDirection * 100}%, 0, 0)`,
                  opacity: 0.55,
                },
              ],
              { duration: 320, easing, fill: "both" },
            );
            const enterAnim = nextCanvas.animate(
              [
                { transform: `translate3d(${slideDirection * 100}%, 0, 0)`, opacity: 0.85 },
                { transform: "translate3d(0, 0, 0)", opacity: 1 },
              ],
              { duration: 320, easing, fill: "both" },
            );
            activeSlideAnimations = [exitAnim, enterAnim];
            enterAnim.onfinish = () => {
              if (exitingCanvas !== prevCanvas) return;
              prevCanvas.remove();
              releaseCanvas(prevCanvas);
              exitingCanvas = undefined;
              activeSlideAnimations = [];
              nextCanvas.style.position = "";
              nextCanvas.style.zIndex = "";
              nextCanvas.style.willChange = "";
            };
          } else {
            // 保留旧画布，等新画布完成后一次替换，避免调整宽度时闪白。
            replacePage(target, canvas, text);
            displayedCanvas = canvas;
            published = true;
          }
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

  // 文本块提取独立于主 Canvas 渲染，避免开关编辑模式时重绘整页画布。
  watch(
    [options.pdfDocument, options.pageNumber, options.visible, textEditEnabled],
    ([document, pageNumber, visible, enabled], _prev, onCleanup) => {
      if (document !== cachedTextContent?.doc) {
        cachedTextContent = undefined;
      }
      if (
        !enabled ||
        !visible ||
        !document ||
        document.isPureXfa ||
        !options.onTextBlocks ||
        pageNumber < 1 ||
        pageNumber > document.numPages
      ) {
        return;
      }
      if (
        cachedTextContent &&
        cachedTextContent.doc === document &&
        cachedTextContent.pageNumber === pageNumber
      ) {
        options.onTextBlocks(pageNumber, cachedTextContent.items);
        return;
      }
      let cancelled = false;
      onCleanup(() => {
        cancelled = true;
      });
      void (async () => {
        try {
          const page = await document.getPage(pageNumber);
          if (cancelled) return;
          const content = await page.getTextContent();
          if (cancelled) return;
          cachedTextContent = { doc: document, pageNumber, items: content.items };
          options.onTextBlocks?.(pageNumber, content.items);
        } catch {
          // 文本层提取失败不影响预览，编辑标签页会提示当前页无可编辑文本。
        }
      })();
    },
    { flush: "post", immediate: true },
  );

  function getXfaFieldInfo(elementId: string) {
    return xfaFieldMap.get(elementId);
  }

  return {
    viewport,
    displayViewport,
    pageReady,
    renderError,
    getXfaFieldInfo,
  };
}
