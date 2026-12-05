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

interface PdfRenderTask {
  promise: Promise<void>;
  cancel(): void;
}

interface PdfPageProxy {
  getViewport(params: { scale: number }): PdfViewport;
  getAnnotations(): Promise<PdfAnnotation[]>;
  getTextContent(): Promise<{ items: PdfTextItem[] }>;
  render(params: { canvas: HTMLCanvasElement; viewport: PdfViewport }): PdfRenderTask;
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

function openDocumentTask(
  pdfjs: PdfJsModule,
  bytes: Uint8Array,
  enableXfa = false,
): PdfLoadingTask {
  return pdfjs.getDocument({
    data: bytes.slice(),
    cMapUrl: `${PDFJS_DIR}web/cmaps/`,
    cMapPacked: true,
    standardFontDataUrl: `${PDFJS_DIR}web/standard_fonts/`,
    iccUrl: `${PDFJS_DIR}web/iccs/`,
    wasmUrl: `${PDFJS_DIR}web/wasm/`,
    disableStream: true,
    disableAutoFetch: true,
    enableXfa,
    enableWebGPU: false,
    canvasMaxAreaInBytes: 24 * 1024 * 1024,
    maxImageSize: 30_000_000,
    verbosity: 0,
  });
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
  height: number;
}

function extractTextSpans(viewport: PdfViewport, items: PdfTextItem[]): TextSpan[] {
  const spans: TextSpan[] = [];
  for (const item of items) {
    const raw = (item.str ?? "").trim();
    if (!raw || raw.length > 60 || !Array.isArray(item.transform) || item.transform.length < 6) {
      continue;
    }
    const tx = item.transform[4] ?? 0;
    const ty = item.transform[5] ?? 0;
    const pt = viewport.convertToViewportPoint(tx, ty);
    const x = pt[0] ?? 0;
    const y = pt[1] ?? 0;
    const h =
      typeof item.height === "number" && Number.isFinite(item.height) && item.height > 0
        ? item.height
        : 11;
    const w =
      typeof item.width === "number" && Number.isFinite(item.width) ? item.width : raw.length * 8;
    spans.push({ text: raw, x, y: Math.max(0, y - h), right: x + w, height: h });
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

    const verticalDiff = Math.abs(span.y - box.y);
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

    const aboveGap = box.y - (span.y + span.height);
    const alignDiff = Math.abs(span.x - box.x);
    if (aboveGap >= -2 && aboveGap <= 24 && alignDiff <= 36) {
      const score = Math.max(0, aboveGap) + alignDiff * 1.5 + 10;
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

function inferVisualKind(label: string): ControlKind {
  const lower = label.toLowerCase();
  if (
    lower.includes("签章") ||
    lower.includes("签字") ||
    lower.includes("盖章") ||
    lower.includes("签名")
  ) {
    return "SIGNATURE";
  }
  if (lower.includes("日期") || lower.includes("时间") || lower.includes("date")) {
    return "DATE";
  }
  if (lower.includes("备注") || lower.includes("说明") || lower.includes("意见")) {
    return "TEXTAREA";
  }
  return "TEXT";
}

function extractFallbackTextControls(
  pageNumber: number,
  pageWidth: number,
  pageHeight: number,
  spans: TextSpan[],
  seqStart: number,
): ParsedPdfControl[] {
  const controls: ParsedPdfControl[] = [];
  let seq = seqStart;

  for (const span of spans) {
    if (controls.length >= 120) break;
    const raw = span.text.trim();
    if (!raw) continue;

    if (/[□☐☑☒]/.test(raw)) {
      const label = cleanLabelText(raw.replace(/[□☐☑☒]/g, "")) || `选项 ${++seq}`;
      controls.push({
        tempId: `local-vis-${pageNumber}-${++seq}`,
        name: `checkbox_${seq}`,
        label,
        kind: "CHECKBOX",
        pageNumber,
        x: round1(Math.max(0, span.x)),
        y: round1(Math.max(0, span.y)),
        width: round1(Math.min(pageWidth - span.x, Math.max(90, label.length * 12 + 24))),
        height: 22,
        defaultValue: raw.includes("☑") || raw.includes("☒"),
        required: false,
        readOnly: false,
        fontSize: 10.5,
        labelPosition: "NONE",
        placeholder: label,
      });
      continue;
    }

    const underlineMatch = /_{3,}/.exec(raw);
    if (underlineMatch) {
      const prefix = cleanLabelText(raw.slice(0, underlineMatch.index)) || `填空项 ${++seq}`;
      const kind = inferVisualKind(prefix);
      const w = round1(Math.min(pageWidth - span.x, Math.max(110, span.right - span.x)));
      controls.push({
        tempId: `local-vis-${pageNumber}-${++seq}`,
        name: `line_${seq}`,
        label: prefix,
        kind,
        pageNumber,
        x: round1(Math.max(0, span.x)),
        y: round1(Math.max(0, span.y)),
        width: w,
        height: kind === "TEXTAREA" ? 56 : 24,
        required: false,
        readOnly: false,
        fontSize: 10.5,
        labelPosition: prefix ? "LEFT" : "NONE",
        labelWidth: prefix ? 68 : undefined,
      });
      continue;
    }

    if ((raw.endsWith(":") || raw.endsWith("：")) && raw.length <= 24) {
      const label = cleanLabelText(raw);
      if (!label) continue;
      const startX = span.right + 6;
      const avail = pageWidth - 28 - startX;
      if (avail < 48 || span.y + 24 > pageHeight) continue;
      const kind = inferVisualKind(label);
      controls.push({
        tempId: `local-vis-${pageNumber}-${++seq}`,
        name: `prompt_${seq}`,
        label,
        kind,
        pageNumber,
        x: round1(startX),
        y: round1(Math.max(0, span.y - 2)),
        width: round1(Math.min(200, avail)),
        height: kind === "TEXTAREA" ? 56 : 24,
        required: false,
        readOnly: false,
        fontSize: 10.5,
        labelPosition: "NONE",
        placeholder: kind === "SIGNATURE" ? "签章处" : undefined,
      });
    }
  }
  return controls;
}

/**
 * 纯前端离线降级解析：优先提取 AcroForm，无 AcroForm 时启发式拆解纯文本表单占位符，
 * 纯扫描图返回 IMAGE_ONLY（包含各页尺寸以便设为参考底图）。
 */
export async function parsePdfTemplate(
  bytes: Uint8Array,
  filename: string,
): Promise<ParsedPdfTemplate> {
  const pdfjs = await loadComposerPdfJs();
  const loadingTask = openDocumentTask(pdfjs, bytes, false);

  try {
    const doc = await loadingTask.promise;
    const pagesMeta: { pageNumber: number; width: number; height: number }[] = [];
    const acroControls: ParsedPdfControl[] = [];
    const fallbackControls: ParsedPdfControl[] = [];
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

        acroControls.push({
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

        acroControls.push({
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

      if (acroControls.length === 0) {
        const inferred = extractFallbackTextControls(
          pageNumber,
          viewport.width,
          viewport.height,
          spans,
          seq,
        );
        seq += inferred.length;
        fallbackControls.push(...inferred);
      }

      page.cleanup();
    }

    if (acroControls.length > 0) {
      return {
        filename,
        source: "ACROFORM",
        pageCount: doc.numPages,
        pages: pagesMeta,
        controls: acroControls,
        notice: "已在本地解析出标准 AcroForm 交互表单控件。",
      };
    }

    if (fallbackControls.length > 0) {
      return {
        filename,
        source: "LAYOUT_INFERRED",
        pageCount: doc.numPages,
        pages: pagesMeta,
        controls: fallbackControls,
        notice: "已通过文本排版特征拆解出可复用控件，建议配合参考底图微调坐标。",
      };
    }

    return {
      filename,
      source: "IMAGE_ONLY",
      pageCount: doc.numPages,
      pages: pagesMeta,
      controls: [],
      notice: "该 PDF 为纯图形、扫描件或未含可识别占位符。可直接作为画布参考底图载入。",
    };
  } finally {
    await loadingTask.destroy().catch(() => undefined);
  }
}

/**
 * 将本地 PDF 的每一页离屏渲染为仅驻留内存的 blob URL，用于画布参考底图（绝不落盘）。
 */
export async function renderPdfPagesAsBackgrounds(
  bytes: Uint8Array,
  scale = 1.5,
): Promise<string[]> {
  const pdfjs = await loadComposerPdfJs();
  const loadingTask = openDocumentTask(pdfjs, bytes, true);
  const urls: string[] = [];

  try {
    const doc = await loadingTask.promise;
    const maxPages = Math.min(doc.numPages, 30);
    for (let pageNumber = 1; pageNumber <= maxPages; pageNumber += 1) {
      const page = await doc.getPage(pageNumber);
      const viewport = page.getViewport({ scale });
      const canvas = window.document.createElement("canvas");
      canvas.width = Math.max(1, Math.round(viewport.width));
      canvas.height = Math.max(1, Math.round(viewport.height));

      const task = page.render({ canvas, viewport });
      await task.promise;

      const blob = await new Promise<Blob | null>((resolve) =>
        canvas.toBlob((result) => resolve(result), "image/png"),
      );
      if (blob) {
        urls.push(URL.createObjectURL(blob));
      } else {
        urls.push("");
      }
      canvas.width = 0;
      canvas.height = 0;
      page.cleanup();
    }
    return urls;
  } catch (error) {
    revokeBackgroundUrls(urls);
    throw error;
  } finally {
    await loadingTask.destroy().catch(() => undefined);
  }
}

export function revokeBackgroundUrls(urls: string[]): void {
  for (const url of urls) {
    if (url && url.startsWith("blob:")) {
      URL.revokeObjectURL(url);
    }
  }
}
