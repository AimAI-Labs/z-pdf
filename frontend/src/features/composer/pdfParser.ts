import type { ControlKind, ControlOption, ParsedPdfControl, ParsedPdfTemplate } from "./types";

interface PdfViewport {
  width: number;
  height: number;
  convertToViewportPoint(x: number, y: number): number[];
}

interface PdfAnnotation {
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
  options?: { exportValue?: string; displayValue?: string }[];
  defaultAppearanceData?: { fontSize?: number };
}

interface PdfTextItem {
  str?: string;
  transform?: number[];
  width?: number;
  height?: number;
}

interface PdfPageProxy {
  getViewport(params: { scale: number }): PdfViewport;
  getAnnotations(): Promise<PdfAnnotation[]>;
  getTextContent(): Promise<{ items: PdfTextItem[] }>;
  cleanup(): boolean;
}

interface PdfDocumentProxy {
  numPages: number;
  getPage(pageNumber: number): Promise<PdfPageProxy>;
}

interface PdfLoadingTask {
  promise: Promise<PdfDocumentProxy>;
  destroy(): Promise<void>;
}

interface PdfJsModule {
  version: string;
  GlobalWorkerOptions: { workerSrc: string; rendererSrc: string };
  getDocument(settings: Record<string, unknown>): PdfLoadingTask;
}

const PDFJS_VERSION = "6.5.438";
const PDFJS_DIR = `/vendor/pdfjs/${PDFJS_VERSION}/`;
let pdfModulePromise: Promise<PdfJsModule> | undefined;

function loadComposerPdfJs(): Promise<PdfJsModule> {
  if (!pdfModulePromise) {
    const url = new URL(`${PDFJS_DIR}build/pdf.mjs`, window.location.origin).href;
    pdfModulePromise = (import(/* @vite-ignore */ url) as Promise<PdfJsModule>)
      .then((pdf) => {
        if (pdf.version !== PDFJS_VERSION) {
          throw new Error("PDF.js 版本不匹配，无法解析模板。");
        }
        pdf.GlobalWorkerOptions.workerSrc = `${PDFJS_DIR}build/pdf.worker.mjs`;
        pdf.GlobalWorkerOptions.rendererSrc = `${PDFJS_DIR}build/pdf.renderer.mjs`;
        return pdf;
      })
      .catch((error: unknown) => {
        pdfModulePromise = undefined;
        throw error;
      });
  }
  return pdfModulePromise;
}

function round1(value: number): number {
  return Math.round(value * 10) / 10;
}

function rectToTopLeftBox(
  viewport: PdfViewport,
  rect: number[],
): {
  x: number;
  y: number;
  width: number;
  height: number;
} | null {
  if (!Array.isArray(rect) || rect.length !== 4) return null;
  const p1 = viewport.convertToViewportPoint(rect[0] ?? 0, rect[1] ?? 0);
  const p2 = viewport.convertToViewportPoint(rect[2] ?? 0, rect[3] ?? 0);
  const left = Math.min(p1[0] ?? 0, p2[0] ?? 0);
  const top = Math.min(p1[1] ?? 0, p2[1] ?? 0);
  const right = Math.max(p1[0] ?? 0, p2[0] ?? 0);
  const bottom = Math.max(p1[1] ?? 0, p2[1] ?? 0);
  const width = Math.max(8, right - left);
  const height = Math.max(8, bottom - top);
  return {
    x: round1(Math.max(0, left)),
    y: round1(Math.max(0, top)),
    width: round1(width),
    height: round1(height),
  };
}

interface TextSpan {
  text: string;
  x: number;
  y: number;
  right: number;
}

function extractTextSpans(viewport: PdfViewport, items: PdfTextItem[]): TextSpan[] {
  const spans: TextSpan[] = [];
  for (const item of items) {
    const raw = (item.str ?? "").trim();
    if (!raw || raw.length > 40 || !Array.isArray(item.transform) || item.transform.length < 6) {
      continue;
    }
    const tx = item.transform[4] ?? 0;
    const ty = item.transform[5] ?? 0;
    const pt = viewport.convertToViewportPoint(tx, ty);
    const x = pt[0] ?? 0;
    const y = pt[1] ?? 0;
    const w =
      typeof item.width === "number" && Number.isFinite(item.width) ? item.width : raw.length * 8;
    spans.push({ text: raw, x, y, right: x + w });
  }
  return spans;
}

function cleanLabelText(text: string): string {
  return text.replace(/[:：\s*＊]+$/g, "").trim();
}

function findNearbyLabel(
  spans: TextSpan[],
  box: { x: number; y: number; width: number; height: number },
): string {
  let bestText = "";
  let bestScore = Number.POSITIVE_INFINITY;

  for (const span of spans) {
    const candidate = cleanLabelText(span.text);
    if (!candidate || candidate.length > 24) continue;

    // 1. 左侧同排标签
    const verticalDiff = Math.abs(span.y - (box.y + box.height * 0.65));
    const horizontalGap = box.x - span.right;
    if (
      verticalDiff <= Math.max(14, box.height * 0.6) &&
      horizontalGap >= -4 &&
      horizontalGap <= 90
    ) {
      const score = horizontalGap + verticalDiff * 2;
      if (score < bestScore) {
        bestScore = score;
        bestText = candidate;
      }
    }

    // 2. 正上方标签
    const aboveGap = box.y - span.y;
    const alignDiff = Math.abs(span.x - box.x);
    if (aboveGap >= 0 && aboveGap <= 26 && alignDiff <= 36) {
      const score = aboveGap + alignDiff * 1.5 + 10;
      if (score < bestScore) {
        bestScore = score;
        bestText = candidate;
      }
    }
  }
  return bestText;
}

function normalizeDefaultValue(raw: unknown): string | boolean | undefined {
  if (typeof raw === "boolean") return raw;
  if (typeof raw === "string") return raw;
  if (Array.isArray(raw) && raw.length > 0 && typeof raw[0] === "string") return raw[0];
  return undefined;
}

function inferKind(annot: PdfAnnotation, name: string, label: string): ControlKind | null {
  if (annot.pushButton) return null;
  if (annot.fieldType === "Sig") return "SIGNATURE";
  if (annot.fieldType === "Ch") return "SELECT";
  if (annot.fieldType === "Btn") {
    if (annot.radioButton) return "RADIO";
    return "CHECKBOX";
  }
  if (annot.fieldType === "Tx") {
    if (annot.multiLine) return "TEXTAREA";
    const hint = `${name} ${label}`.toLowerCase();
    if (hint.includes("date") || hint.includes("日期") || hint.includes("时间")) {
      return "DATE";
    }
    return "TEXT";
  }
  return null;
}

/**
 * 使用离线同源 PDF.js 解析本地 PDF 的 AcroForm 控件，输出结构化控件清单（不持久化原始 PDF）。
 */
export async function parsePdfTemplate(
  bytes: Uint8Array,
  filename: string,
): Promise<ParsedPdfTemplate> {
  const pdfjs = await loadComposerPdfJs();
  const loadingTask = pdfjs.getDocument({
    data: bytes.slice(),
    cMapUrl: `${PDFJS_DIR}web/cmaps/`,
    cMapPacked: true,
    standardFontDataUrl: `${PDFJS_DIR}web/standard_fonts/`,
    iccUrl: `${PDFJS_DIR}web/iccs/`,
    wasmUrl: `${PDFJS_DIR}web/wasm/`,
    disableStream: true,
    disableAutoFetch: true,
    enableXfa: false,
    enableWebGPU: false,
    verbosity: 0,
  });

  try {
    const doc = await loadingTask.promise;
    const pagesMeta: { pageNumber: number; width: number; height: number }[] = [];
    const controls: ParsedPdfControl[] = [];
    let seq = 0;

    for (let pageNumber = 1; pageNumber <= doc.numPages; pageNumber += 1) {
      const page = await doc.getPage(pageNumber);
      const viewport = page.getViewport({ scale: 1 });
      pagesMeta.push({
        pageNumber,
        width: round1(viewport.width),
        height: round1(viewport.height),
      });

      const [annotations, textContent] = await Promise.all([
        page.getAnnotations(),
        page.getTextContent(),
      ]);
      const spans = extractTextSpans(viewport, textContent.items ?? []);

      const radioGroups = new Map<
        string,
        {
          name: string;
          label: string;
          boxes: { x: number; y: number; width: number; height: number }[];
          options: ControlOption[];
          defaultValue?: string;
          required: boolean;
          readOnly: boolean;
          fontSize?: number;
        }
      >();

      for (const annot of annotations) {
        if (annot.subtype !== "Widget" || !annot.rect) continue;
        const box = rectToTopLeftBox(viewport, annot.rect);
        if (!box) continue;

        const fieldName = (annot.fieldName ?? "").trim() || `field_${pageNumber}_${++seq}`;
        const altLabel = cleanLabelText(annot.alternativeText ?? "");
        const inferredLabel = altLabel || findNearbyLabel(spans, box) || fieldName;
        const kind = inferKind(annot, fieldName, inferredLabel);
        if (!kind) continue;

        const fontSizeRaw = annot.defaultAppearanceData?.fontSize;
        const fontSize =
          typeof fontSizeRaw === "number" && fontSizeRaw >= 6 && fontSizeRaw <= 48
            ? round1(fontSizeRaw)
            : 10.5;

        if (kind === "RADIO") {
          const optValue =
            (annot.buttonValue ?? annot.exportValue ?? "").trim() || `opt_${seq + 1}`;
          const nearbyOptLabel = findNearbyLabel(spans, box);
          const optLabel =
            nearbyOptLabel && nearbyOptLabel !== inferredLabel ? nearbyOptLabel : optValue;

          const existing = radioGroups.get(fieldName);
          if (existing) {
            existing.boxes.push(box);
            existing.options.push({ value: optValue, label: optLabel });
          } else {
            const rawVal = normalizeDefaultValue(annot.fieldValue);
            radioGroups.set(fieldName, {
              name: fieldName,
              label: altLabel || fieldName,
              boxes: [box],
              options: [{ value: optValue, label: optLabel }],
              defaultValue: typeof rawVal === "string" ? rawVal : undefined,
              required: Boolean(annot.required),
              readOnly: Boolean(annot.readOnly),
              fontSize,
            });
          }
          continue;
        }

        let options: ControlOption[] | undefined;
        if (kind === "SELECT" && Array.isArray(annot.options)) {
          options = annot.options
            .map((opt, idx) => {
              const value = (opt.exportValue ?? opt.displayValue ?? `opt_${idx + 1}`).trim();
              const label = (opt.displayValue ?? opt.exportValue ?? value).trim();
              return { value, label };
            })
            .filter((opt) => opt.value.length > 0);
        }

        let defaultValue = normalizeDefaultValue(annot.fieldValue);
        if (kind === "CHECKBOX") {
          defaultValue =
            typeof defaultValue === "string"
              ? defaultValue !== "Off" && defaultValue !== ""
              : Boolean(defaultValue);
        }

        controls.push({
          tempId: `parsed-${pageNumber}-${++seq}`,
          name: fieldName,
          label: inferredLabel,
          kind,
          pageNumber,
          x: box.x,
          y: box.y,
          width: box.width,
          height: box.height,
          defaultValue,
          required: Boolean(annot.required),
          readOnly: Boolean(annot.readOnly),
          maxLength:
            typeof annot.maxLen === "number" && annot.maxLen > 0 ? annot.maxLen : undefined,
          fontSize,
          labelPosition: "NONE",
          options,
          placeholder: kind === "SIGNATURE" ? "签章处" : undefined,
        });
      }

      for (const group of radioGroups.values()) {
        const minX = Math.min(...group.boxes.map((b) => b.x));
        const minY = Math.min(...group.boxes.map((b) => b.y));
        const maxX = Math.max(...group.boxes.map((b) => b.x + b.width));
        const maxY = Math.max(...group.boxes.map((b) => b.y + b.height));
        const spanX = maxX - minX;
        const spanY = maxY - minY;
        const vertical = group.boxes.length > 1 && spanY > spanX * 1.2;

        controls.push({
          tempId: `parsed-${pageNumber}-${++seq}`,
          name: group.name,
          label: group.label,
          kind: "RADIO",
          pageNumber,
          x: round1(minX),
          y: round1(minY),
          width: round1(Math.max(vertical ? 140 : Math.max(180, spanX + 56), spanX + 20)),
          height: round1(Math.max(vertical ? Math.max(54, spanY + 12) : 26, spanY + 8)),
          defaultValue: group.defaultValue,
          required: group.required,
          readOnly: group.readOnly,
          fontSize: group.fontSize,
          labelPosition: "NONE",
          options: group.options,
          radioDirection: vertical ? "vertical" : "horizontal",
        });
      }

      page.cleanup();
    }

    return {
      filename,
      pageCount: doc.numPages,
      pages: pagesMeta,
      controls,
    };
  } finally {
    await loadingTask.destroy().catch(() => undefined);
  }
}
