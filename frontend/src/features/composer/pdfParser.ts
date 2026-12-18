import {
  loadDocument,
  loadPdfModule,
  releaseCanvas,
  renderPageToCanvas,
  type PdfAnnotation,
  type PdfTextItem,
  type Viewport as PdfViewport,
} from "@/lib/pdfjs";
import type { ControlKind, ControlOption, ParsedPdfControl, ParsedPdfTemplate } from "./types";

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
    if (!raw || raw.length > 512 || !Array.isArray(item.transform) || item.transform.length < 6) {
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
  if (Array.isArray(raw) && raw.length === 1 && typeof raw[0] === "string") return raw[0];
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

// PDF.js 的文本项可能包含整行。离线模式没有逐字坐标，按全角、半角宽度估算分隔点。
function splitFallbackSpan(span: TextSpan): TextSpan[] {
  const parts = span.text.split(
    /([□☐☑☒]|[_＿]{3,}|[（(][\p{Script=Han} ]{1,16}(?:单位|名称|姓名)[）)]|\s{2,})/u,
  );
  if (parts.length === 1) return [span];
  const widths = parts.map((part) => part.replace(/\P{ASCII}/gu, "xx").length);
  const unit = (span.right - span.x) / widths.reduce((a, b) => a + b, 0);
  let x = span.x;
  const result: TextSpan[] = [];
  for (const [i, text] of parts.entries()) {
    const right = x + widths[i]! * unit;
    if (text.trim()) result.push({ ...span, text: text.trim(), x, right });
    x = right;
  }
  return result;
}

function extractFallbackTextControls(
  pageNumber: number,
  pageWidth: number,
  pageHeight: number,
  spans: TextSpan[],
  seqStart: number,
): ParsedPdfControl[] {
  const controls: ParsedPdfControl[] = [];
  const parts = spans.flatMap(splitFallbackSpan);
  let seq = seqStart;

  for (const span of parts) {
    if (controls.length >= 120) break;
    const raw = span.text;
    const check = /^[□☐☑☒]$/.test(raw);
    const underline = /^[_＿]{3,}$/.test(raw);
    const hint = /^[（(][\p{Script=Han} ]{1,16}(?:单位|名称|姓名)[）)]$/u.test(raw);
    const seal = /^.{1,20}[（(]\s*(?:盖章|公章|章|签章|签字|签名)\s*[）)]$/.test(raw);
    if (!check && !underline && !hint && !seal && !(raw.length <= 24 && /[:：]$/.test(raw)))
      continue;

    let next: TextSpan | undefined;
    let nextMark = pageWidth;
    let nextY = pageHeight;
    let followedByChoices = false;
    for (const other of parts) {
      if (other === span) continue;
      const dy = other.y - span.y;
      if (Math.abs(dy) <= 6 && other.x >= span.right - 1) {
        if (!next || other.x < next.x) next = other;
        if (/^[□☐☑☒]$/.test(other.text)) nextMark = Math.min(nextMark, other.x);
      } else if (dy > 6) {
        nextY = Math.min(nextY, other.y);
        if (dy < span.height + 12 && /^[□☐☑☒]$/.test(other.text)) followedByChoices = true;
      }
    }

    let label: string;
    let kind: ControlKind;
    let x = span.x;
    let y = span.y;
    let width = span.right - x;
    let height = span.height;
    let prefix: string;
    if (check) {
      const caption = next && next.x < nextMark && next.x - span.right < 36 ? next.text : "";
      label = cleanLabelText(caption.replace(/[/／、\s]+$/, "")) || `选项 ${seq + 1}`;
      kind = "CHECKBOX";
      prefix = "checkbox";
      width = Math.min(nextMark - x, width + 10 + label.length * 11);
    } else if (underline || hint) {
      label = hint ? raw.slice(1, -1).trim() : findNearbyLabel(parts, { x, y, width, height });
      label ||= `填空项 ${seq + 1}`;
      prefix = hint ? "hint" : "line";
      kind = inferVisualKind(label);
    } else {
      label = cleanLabelText(raw);
      if (!label || (followedByChoices && label.includes("意见"))) continue;
      kind = seal ? "SIGNATURE" : inferVisualKind(label);
      prefix = seal ? "seal" : "prompt";
      x = span.right + 4;
      width = Math.min(seal ? 76 : 200, (next ? next.x - 4 : pageWidth - 28) - x);
      if (width < (seal ? 24 : 40)) continue;
      y = Math.max(0, y - 2);
      height = Math.min(seal ? 28 : kind === "TEXTAREA" ? 56 : 20, nextY - y - 2);
    }

    width = Math.min(width, pageWidth - x);
    height = Math.min(height, pageHeight - y);
    if (width < 8 || height < 6) continue;
    controls.push({
      tempId: `local-vis-${pageNumber}-${++seq}`,
      name: `${prefix}_${seq}`,
      label,
      kind,
      pageNumber,
      x: round1(Math.max(0, x)),
      y: round1(Math.max(0, y)),
      width: round1(width),
      height: round1(height),
      defaultValue: check ? "☑☒".includes(raw) : undefined,
      required: false,
      readOnly: false,
      fontSize: 10.5,
      labelPosition: "NONE",
      placeholder: check ? label : kind === "SIGNATURE" ? "签章处" : undefined,
    });
  }
  // 离线解析无法取得表格框线，仅保留已有表单区域内的文字。优先为可填写控件留出名额。
  if (!controls.length) return controls;
  const top = Math.min(...controls.map((c) => c.y)) - 40;
  const bottom = Math.max(...controls.map((c) => c.y + c.height)) + 60;
  for (let i = 0; i < parts.length && controls.length < 120; i++) {
    const span = parts[i]!;
    if (span.y < top || span.y > bottom || span.text.length > 60) continue;
    const cx = (span.x + span.right) / 2;
    const cy = span.y + span.height / 2;
    if (controls.some((c) => cx >= c.x && cx <= c.x + c.width && cy >= c.y && cy <= c.y + c.height))
      continue;

    let text = span.text;
    let label = cleanLabelText(text) || text;
    let right = span.right;
    const next = parts[i + 1];
    if (text === "日" && next?.text === "期" && Math.abs(span.y - next.y) <= 4) {
      const gap = next.x - right;
      if (gap >= 0 && gap <= 4 * span.height) {
        text = "日" + "　".repeat(Math.round(gap / span.height)) + "期";
        label = "日期";
        right = next.right;
        i++;
      }
    }
    const width = Math.min(pageWidth, right) - span.x;
    if (width < 4 || span.x < 0 || span.y + span.height > pageHeight) continue;
    controls.push({
      tempId: `local-vis-${pageNumber}-${++seq}`,
      name: `label_${seq}`,
      label,
      kind: "LABEL",
      pageNumber,
      x: round1(span.x),
      y: round1(span.y),
      width: round1(width),
      height: round1(span.height),
      defaultValue: text,
      required: false,
      readOnly: true,
      fontSize: round1(span.height),
      labelPosition: "NONE",
    });
  }
  return controls.sort((a, b) => a.y - b.y || a.x - b.x);
}

/**
 * 纯前端离线降级解析：优先提取 AcroForm，无 AcroForm 时启发式拆解纯文本表单占位符，
 * 纯扫描图返回 IMAGE_ONLY（包含各页尺寸以便设为参考底图）。
 */
export async function parsePdfTemplate(
  bytes: Uint8Array,
  filename: string,
): Promise<ParsedPdfTemplate> {
  const pdfjs = await loadPdfModule();
  const loadingTask = loadDocument(pdfjs, bytes, false, 0);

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
            const rawVal = normalizeDefaultValue(annot.defaultFieldValue);
            radioGroups.set(fieldName, {
              name: fieldName,
              label: altLabel || fieldName,
              boxes: [box],
              options: [{ value: optValue, label: optLabel }],
              defaultValue: typeof rawVal === "string" && rawVal !== "Off" ? rawVal : undefined,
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

        let defaultValue =
          kind === "SIGNATURE" ? undefined : normalizeDefaultValue(annot.defaultFieldValue);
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
  const pdfjs = await loadPdfModule();
  const loadingTask = loadDocument(pdfjs, bytes, true, 0);
  const urls: string[] = [];

  try {
    const doc = await loadingTask.promise;
    const maxPages = Math.min(doc.numPages, 30);
    for (let pageNumber = 1; pageNumber <= maxPages; pageNumber += 1) {
      const page = await doc.getPage(pageNumber);
      const viewport = page.getViewport({ scale });
      const canvas = window.document.createElement("canvas");
      const task = renderPageToCanvas(pdfjs, page, {
        canvas,
        viewport,
        pixelRatio: 1,
        styleSize: false,
      });
      await task.promise;

      const blob = await new Promise<Blob | null>((resolve) =>
        canvas.toBlob((result) => resolve(result), "image/png"),
      );
      if (blob) {
        urls.push(URL.createObjectURL(blob));
      } else {
        urls.push("");
      }
      releaseCanvas(canvas);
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
