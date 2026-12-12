export interface Viewport {
  width: number;
  height: number;
  scale: number;
  userUnit: number;
  viewBox: readonly [number, number, number, number];
  clone(settings?: { scale?: number; dontFlip?: boolean }): Viewport;
  convertToViewportPoint(x: number, y: number): number[];
  convertToPdfPoint(x: number, y: number): number[];
}

export interface RenderTask {
  promise: Promise<void>;
  cancel(): void;
}

export interface PdfAnnotation {
  id?: string;
  subtype?: string;
  fieldType?: string;
  fieldName?: string;
  alternativeText?: string;
  rect?: number[];
  multiLine?: boolean;
  maxLen?: number;
  readOnly?: boolean;
  required?: boolean;
  checkBox?: boolean;
  radioButton?: boolean;
  pushButton?: boolean;
  buttonValue?: string;
  exportValue?: string;
  fieldValue?: unknown;
  defaultFieldValue?: unknown;
  options?: { exportValue?: string; displayValue?: string }[];
  defaultAppearanceData?: { fontSize?: number };
}

export interface PdfTextItem {
  str?: string;
  transform?: number[];
  width?: number;
  height?: number;
  fontName?: string;
  hasEOL?: boolean;
  dir?: string;
}

export interface PdfOptionalContentGroup {
  name?: string | null;
  intent?: string[] | null;
  visible: boolean;
}

export interface PdfOptionalContentConfig extends Iterable<[string, PdfOptionalContentGroup]> {
  setVisibility(id: string, visible?: boolean, preserveRB?: boolean): void;
  getGroup(id: string): PdfOptionalContentGroup | null;
  getOrder(): unknown[] | null;
}

export interface PdfPage {
  getViewport(settings: { scale: number }): Viewport;
  getXfa(): Promise<object | null>;
  getAnnotations(): Promise<PdfAnnotation[]>;
  getTextContent(): Promise<{ items: PdfTextItem[] }>;
  render(settings: {
    canvas: HTMLCanvasElement;
    viewport: Viewport;
    intent?: string;
    annotationMode?: number;
    transform?: number[];
    optionalContentConfigPromise?: Promise<PdfOptionalContentConfig>;
  }): RenderTask;
  streamTextContent(): ReadableStream;
  cleanup(): boolean;
}

export interface PdfDocument {
  numPages: number;
  isPureXfa: boolean;
  getPage(pageNumber: number): Promise<PdfPage>;
  getOptionalContentConfig?: (params?: { intent?: string }) => Promise<PdfOptionalContentConfig>;
  getMetadata(): Promise<{
    info?: {
      IsAcroFormPresent?: boolean;
      IsXFAPresent?: boolean;
      PDFFormatVersion?: string;
      Title?: string;
      Author?: string;
      Subject?: string;
      Keywords?: string;
      Creator?: string;
      Producer?: string;
      CreationDate?: string;
      ModDate?: string;
      Trapped?: string | { name?: string };
      IsLinearized?: boolean;
      IsSignaturesPresent?: boolean;
      IsTagged?: boolean;
      Language?: string;
    };
  }>;
}

export interface LoadingTask {
  promise: Promise<PdfDocument>;
  destroy(): Promise<void>;
}

interface TextLayer {
  render(): Promise<void>;
  cancel(): void;
}

export interface PdfModule {
  version: string;
  GlobalWorkerOptions: { workerSrc: string; rendererSrc: string };
  AnnotationMode: { ENABLE: number };
  TextLayer: new (settings: {
    textContentSource: ReadableStream;
    container: HTMLElement;
    viewport: Viewport;
  }) => TextLayer;
  XfaLayer: {
    render(settings: { div: HTMLDivElement; viewport: Viewport; xfaHtml: object }): unknown;
  };
  getDocument(settings: Record<string, unknown>): LoadingTask;
}

const PDFJS_VERSION = "6.5.438";
const PDFJS_DIRECTORY = `/vendor/pdfjs/${PDFJS_VERSION}/`;
let modulePromise: Promise<PdfModule> | undefined;
let destroyQueue: Promise<void> = Promise.resolve();

export function loadPdfModule(): Promise<PdfModule> {
  if (!modulePromise) {
    // 使用同源绝对 URL，避免 Vite 开发态向 public 静态模块注入 ?import 触发 transform 报错。
    const url = new URL(`${PDFJS_DIRECTORY}build/pdf.mjs`, window.location.origin).href;
    modulePromise = (import(/* @vite-ignore */ url) as Promise<PdfModule>)
      .then((pdf) => {
        if (pdf.version !== PDFJS_VERSION) {
          throw new Error("PDF.js 版本与工作台不一致。");
        }
        pdf.GlobalWorkerOptions.workerSrc = `${PDFJS_DIRECTORY}build/pdf.worker.mjs`;
        pdf.GlobalWorkerOptions.rendererSrc = `${PDFJS_DIRECTORY}build/pdf.renderer.mjs`;
        return pdf;
      })
      .catch((error: unknown) => {
        modulePromise = undefined;
        throw error;
      });
  }
  return modulePromise;
}

export function loadDocument(
  pdf: PdfModule,
  bytes: Uint8Array,
  enableXfa = true,
  verbosity: number = import.meta.env.DEV ? 1 : 0,
): LoadingTask {
  // 传递字节副本，避免 PDF.js Worker transfer ArrayBuffer 导致工作区内存中的原始字节被 detach。
  return pdf.getDocument({
    data: bytes.slice(),
    cMapUrl: `${PDFJS_DIRECTORY}web/cmaps/`,
    cMapPacked: true,
    standardFontDataUrl: `${PDFJS_DIRECTORY}web/standard_fonts/`,
    iccUrl: `${PDFJS_DIRECTORY}web/iccs/`,
    wasmUrl: `${PDFJS_DIRECTORY}web/wasm/`,
    disableStream: true,
    disableAutoFetch: true,
    enableXfa,
    enableWebGPU: false,
    canvasMaxAreaInBytes: 24 * 1024 * 1024,
    maxImageSize: 30_000_000,
    verbosity,
  });
}

/** 串行化 LoadingTask 销毁队列，避免快照切换或组件卸载时与新文档 Worker 初始化并发竞态。 */
export function enqueuePdfDestroy(task: LoadingTask | null | undefined): Promise<void> {
  if (!task) return destroyQueue;
  destroyQueue = destroyQueue
    .catch(() => undefined)
    .then(() => task.destroy().catch(() => undefined));
  return destroyQueue;
}

export function releaseCanvas(canvas: HTMLCanvasElement): void {
  canvas.width = 0;
  canvas.height = 0;
}

export interface RenderPageCanvasOptions {
  canvas: HTMLCanvasElement;
  viewport: Viewport;
  pixelRatio?: number;
  styleSize?: boolean;
  optionalContentConfigPromise?: Promise<PdfOptionalContentConfig>;
}

export function renderPageToCanvas(
  pdf: PdfModule,
  page: PdfPage,
  options: RenderPageCanvasOptions,
): RenderTask {
  const {
    canvas,
    viewport,
    pixelRatio = 1,
    styleSize = true,
    optionalContentConfigPromise,
  } = options;
  canvas.width = Math.max(1, Math.round(viewport.width * pixelRatio));
  canvas.height = Math.max(1, Math.round(viewport.height * pixelRatio));
  if (styleSize) {
    canvas.style.width = `${viewport.width}px`;
    canvas.style.height = `${viewport.height}px`;
  }
  return page.render({
    canvas,
    viewport,
    intent: "display",
    annotationMode: pdf.AnnotationMode.ENABLE,
    transform: [canvas.width / viewport.width, 0, 0, canvas.height / viewport.height, 0, 0],
    ...(optionalContentConfigPromise ? { optionalContentConfigPromise } : {}),
  });
}
