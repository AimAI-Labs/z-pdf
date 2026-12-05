export interface Viewport {
  width: number;
  height: number;
  scale: number;
  userUnit: number;
  viewBox: readonly [number, number, number, number];
  clone(settings: { dontFlip: boolean }): Viewport;
  convertToViewportPoint(x: number, y: number): number[];
  convertToPdfPoint(x: number, y: number): number[];
}

interface RenderTask {
  promise: Promise<void>;
  cancel(): void;
}

export interface PdfPage {
  getViewport(settings: { scale: number }): Viewport;
  getXfa(): Promise<object | null>;
  render(settings: {
    canvas: HTMLCanvasElement;
    viewport: Viewport;
    annotationMode: number;
    transform: number[];
  }): RenderTask;
  streamTextContent(): ReadableStream;
  cleanup(): boolean;
}

export interface PdfDocument {
  numPages: number;
  isPureXfa: boolean;
  getPage(pageNumber: number): Promise<PdfPage>;
  getMetadata(): Promise<{
    info?: {
      IsAcroFormPresent?: boolean;
      IsXFAPresent?: boolean;
      PDFFormatVersion?: string;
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

interface PdfModule {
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

const version = "6.5.438";
const directory = `/vendor/pdfjs/${version}/`;
let modulePromise: Promise<PdfModule> | undefined;

export function loadPdfModule() {
  if (!modulePromise) {
    // 使用同源绝对 URL，避免 Vite 开发态向 public 静态模块注入 ?import 触发 transform 报错。
    const url = new URL(`${directory}build/pdf.mjs`, window.location.origin).href;
    modulePromise = (import(/* @vite-ignore */ url) as Promise<PdfModule>)
      .then((pdf) => {
        if (pdf.version !== version) {
          throw new Error("PDF.js 版本与工作台不一致。");
        }
        pdf.GlobalWorkerOptions.workerSrc = `${directory}build/pdf.worker.mjs`;
        pdf.GlobalWorkerOptions.rendererSrc = `${directory}build/pdf.renderer.mjs`;
        return pdf;
      })
      .catch((error: unknown) => {
        modulePromise = undefined;
        throw error;
      });
  }
  return modulePromise;
}

export function loadDocument(pdf: PdfModule, bytes: Uint8Array, enableXfa = true) {
  // 传递字节副本，避免 PDF.js Worker transfer ArrayBuffer 导致工作区内存中的原始字节被 detach。
  return pdf.getDocument({
    data: bytes.slice(),
    cMapUrl: `${directory}web/cmaps/`,
    cMapPacked: true,
    standardFontDataUrl: `${directory}web/standard_fonts/`,
    iccUrl: `${directory}web/iccs/`,
    wasmUrl: `${directory}web/wasm/`,
    disableStream: true,
    disableAutoFetch: true,
    enableXfa,
    enableWebGPU: false,
    canvasMaxAreaInBytes: 24 * 1024 * 1024,
    maxImageSize: 30_000_000,
    verbosity: import.meta.env.DEV ? 1 : 0,
  });
}
