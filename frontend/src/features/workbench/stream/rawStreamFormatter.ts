import {
  MAX_FORMAT_STREAM_CHARS,
  annotateDictionaryLine,
  formatContentStreamBody,
} from "../pdfStreamSyntax";
import type { StreamEvent } from "../types";

const SECTION_COMMENT_HINTS: Array<[RegExp, string]> = [
  [/^% \[Trailer 字典\]$/, "% [Trailer 字典] — 文档尾部入口字典（定位根对象与元数据）"],
  [/^% \[Catalog 字典\](.*)$/, "% [Catalog 字典]$1 — PDF 文档根对象"],
  [/^% \[Info 元数据字典\](.*)$/, "% [Info 元数据字典]$1 — 文档作者、生成软件与时间元数据"],
  [/^% \[Catalog \/Perms 字典\](.*)$/, "% [Catalog /Perms 字典]$1 — 文档权限与使用权/认证签名入口"],
  [/^% \[AcroForm 字典\](.*)$/, "% [AcroForm 字典]$1 — 交互式表单与数字签名域根节点"],
  [/^% \[Page 字典\]$/, "% [Page 字典] — 当前页结构定义（页面尺寸、资源、内容与批注）"],
  [/^% \[Page \/Resources\](.*)$/, "% [Page /Resources]$1 — 当前页引用的字体、图像与 XObject 资源"],
  [/^% \[Page \/Contents #(\d+)\](.*)$/, "% [Page /Contents #$1]$2 — 当前页第 $1 段页面绘制内容流"],
  [/^% \[Form XObject\](.*)$/, "% [Form XObject]$1 — 可复用矢量表单 / 印章模板流"],
  [/^% \[Widget 字典\]$/, "% [Widget 字典] — 表单/签名控件在页面上的批注外观字典"],
  [/^% \[批注字典\]$/, "% [批注字典] — 页面批注对象字典"],
  [/^% \[签名字典 \/V\](.*)$/, "% [签名字典 /V]$1 — 数字签名 /ByteRange 与 CMS 载荷字典"],
  [/^% \[Appearance Stream\](.*)$/, "% [Appearance Stream]$1 — 控件或签章的外观绘制流"],
  [/^% \[外观流 \/AP \/N\]$/, "% [外观流 /AP /N] — 控件或签章的正常态外观绘制流"],
];

function isZpdfMetaCommentLine(trimmed: string): boolean {
  if (!trimmed.startsWith("%")) return false;
  if (/^%PDF-\d+\.\d+/.test(trimmed)) return false;
  if (trimmed.startsWith("% ==") || trimmed.startsWith("% --")) return true;
  if (trimmed.startsWith("% ZPDF ")) return true;
  if (
    trimmed.startsWith("% 文件头:") ||
    trimmed.startsWith("% PDF 有效版本:") ||
    trimmed.startsWith("% 文件大小:") ||
    trimmed.startsWith("% 总页数:") ||
    trimmed.startsWith("% 第 ") ||
    trimmed.startsWith("% MediaBox=") ||
    trimmed.startsWith("% [")
  ) {
    return true;
  }
  return false;
}

function annotateSectionComment(trimmed: string): string | null {
  for (const [pattern, replacement] of SECTION_COMMENT_HINTS) {
    if (pattern.test(trimmed)) {
      return trimmed.replace(pattern, replacement);
    }
  }
  const annotMatch = trimmed.match(/^% \[Annotation #(\d+) \/([^\]]+)\](.*)$/);
  if (annotMatch) {
    const [, idx, subtype, rest] = annotMatch;
    return `% [Annotation #${idx} /${subtype}]${rest} — 第 ${idx} 个页面批注/控件（类型 /${subtype}）`;
  }
  return null;
}

function compactDictionaryLines(
  dictLines: string[],
  stripEffectiveComment: boolean,
  closed = true,
): string {
  const entries: string[] = [];
  let trailingComment = "";
  for (const rawLine of dictLines) {
    let item = rawLine.trim();
    if (!item) continue;
    const effMatch = item.match(/\s+(%\s*\(effective=[^)]+\))\s*$/);
    if (effMatch) {
      if (!stripEffectiveComment && !trailingComment) {
        trailingComment = ` ${effMatch[1]}`;
      }
      item = item.slice(0, effMatch.index).trimEnd();
    }
    if (item) entries.push(item);
  }
  return `<<${entries.join(" ")}${closed ? ">>" : ""}${trailingComment}`;
}

export interface RawStreamFormatOptions {
  annotated: boolean;
  formatted: boolean;
  contentStreamOnly?: boolean;
}

function formatDocumentRawStream(rawText: string, options: RawStreamFormatOptions): string {
  const { annotated, formatted } = options;
  const lines = rawText.split(/\r?\n/);
  const out: string[] = [];
  let inStream = false;
  let inDict = false;
  let dictLines: string[] = [];
  let streamLines: string[] = [];
  let pendingBlank = false;
  let remainingStreamBudget = MAX_FORMAT_STREAM_CHARS;

  const flushPendingBlank = () => {
    if (pendingBlank && out.length > 0) {
      out.push("");
      pendingBlank = false;
    }
  };

  for (const line of lines) {
    const trimmed = line.trim();

    if (inStream) {
      if (trimmed === "endstream") {
        inStream = false;
        const rawBody = streamLines.join("\n");
        streamLines = [];

        if (!formatted && !annotated) {
          if (rawBody.length > 0) out.push(rawBody);
        } else if (rawBody.startsWith("<stream ") && rawBody.endsWith(">")) {
          out.push(rawBody);
        } else if (remainingStreamBudget > 0 && rawBody.length <= remainingStreamBudget) {
          const transformed = formatContentStreamBody(rawBody, { formatted, annotated });
          remainingStreamBudget -= transformed.length;
          if (transformed.length > 0) {
            out.push(transformed);
          }
        } else {
          if (rawBody.length > 0) {
            out.push(rawBody);
          }
          if (annotated) {
            out.push("% [提示] 累计流体积超出注释上限，后续内容流保持原始输出");
          }
        }
        out.push(line);
      } else {
        streamLines.push(line);
      }
      continue;
    }

    if (inDict) {
      if (trimmed === ">>") {
        inDict = false;
        out.push(compactDictionaryLines(dictLines, !annotated));
        dictLines = [];
      } else {
        dictLines.push(line);
      }
      continue;
    }

    if (trimmed === "stream") {
      inStream = true;
      streamLines = [];
      flushPendingBlank();
      out.push(line);
      continue;
    }

    if (!annotated && isZpdfMetaCommentLine(trimmed)) {
      continue;
    }

    if (trimmed.length === 0) {
      if (out.length > 0) pendingBlank = true;
      continue;
    }

    flushPendingBlank();

    if (!formatted && trimmed === "<<") {
      inDict = true;
      dictLines = [];
      continue;
    }

    if (annotated) {
      const sectionHint = annotateSectionComment(trimmed);
      if (sectionHint !== null) {
        out.push(sectionHint);
        continue;
      }
      out.push(annotateDictionaryLine(line));
    } else {
      const cleaned = line.replace(/\s+%\s*\(effective=[^)]+\)\s*$/, "");
      out.push(cleaned);
    }
  }

  if (inDict && dictLines.length > 0) {
    out.push(compactDictionaryLines(dictLines, !annotated, false));
  }
  if (inStream && streamLines.length > 0) {
    out.push(...streamLines);
  }

  return out.join("\n").trimEnd();
}

export function formatRawStreamDisplay(rawText: string, options: RawStreamFormatOptions): string {
  if (!rawText) return "";
  if (options.contentStreamOnly === true) {
    return formatContentStreamBody(rawText, {
      formatted: options.formatted,
      annotated: options.annotated,
    });
  }
  return formatDocumentRawStream(rawText, options);
}

export function formatEventRawContent(
  rawText: string,
  eventType: StreamEvent["type"],
  options: { annotated: boolean; formatted: boolean },
): string {
  if (!rawText) return "";
  if (eventType !== "WIDGET" && eventType !== "ANNOTATION") {
    return formatContentStreamBody(rawText, options);
  }
  let source = rawText;
  if (options.annotated && !source.trimStart().startsWith("% [")) {
    const header = eventType === "WIDGET" ? "% [Widget 字典]" : "% [批注字典]";
    source = `${header}\n${source}`;
  }
  return formatDocumentRawStream(source, options);
}
