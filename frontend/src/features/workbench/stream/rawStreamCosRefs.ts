import type { editor } from "monaco-editor";
import { isDelimiterChar, isWhitespaceChar, readBalancedParenString } from "../pdfStreamSyntax";

export const MAX_COS_REF_DECORATIONS = 5_000;
const OVERVIEW_RULER_FULL = 7;

export type CosRefKind = "definition" | "comment" | "reference";

export interface CosRefSpan {
  lineNumber: number;
  startColumn: number;
  endColumn: number;
  token: string;
  objRef: string;
  objNum: number;
  genNum: number;
  kind: CosRefKind;
}

export interface RawStreamCosObject {
  objRef: string;
  objNum: number;
  genNum: number;
  label: string | null;
  count: number;
  firstLine: number;
}

export interface ParsedRawStreamCosRefs {
  decorationSpans: CosRefSpan[];
  spansByLine: Map<number, CosRefSpan[]>;
  objects: RawStreamCosObject[];
  decorationsTruncated: boolean;
}

interface TokenSlice {
  text: string;
  start: number;
  end: number;
}

interface MutableCosObjectEntry {
  objRef: string;
  objNum: number;
  genNum: number;
  label: string | null;
  labelFromSection: boolean;
  count: number;
  firstLine: number;
}

function extractSectionCommentLabel(trimmedComment: string): string | null {
  const bracketMatch = trimmedComment.match(/^%\s*\[([^\]]+)\]/);
  if (bracketMatch?.[1]) {
    return bracketMatch[1].trim();
  }
  const pageMatch = trimmedComment.match(/^%\s*(第\s+\d+\s+页)\b/);
  if (pageMatch?.[1]) {
    return pageMatch[1].trim();
  }
  return null;
}

function readHexOrAngleEnd(line: string, start: number): number {
  let i = start + 1;
  while (i < line.length && line.charCodeAt(i) !== 0x3e) {
    i += 1;
  }
  return Math.min(line.length, i + 1);
}

function readWordEnd(line: string, start: number): number {
  let end = start;
  while (
    end < line.length &&
    !isWhitespaceChar(line.charCodeAt(end)) &&
    !isDelimiterChar(line.charCodeAt(end))
  ) {
    end += 1;
  }
  return end;
}

export function parseRawStreamCosRefs(
  text: string,
  contentStreamOnly = false,
): ParsedRawStreamCosRefs {
  const decorationSpans: CosRefSpan[] = [];
  const spansByLine = new Map<number, CosRefSpan[]>();
  const objectMap = new Map<string, MutableCosObjectEntry>();
  let decorationsTruncated = false;

  if (!text || contentStreamOnly) {
    return { decorationSpans, spansByLine, objects: [], decorationsTruncated };
  }

  const recordSpan = (span: CosRefSpan, label: string | null, labelFromSection: boolean): void => {
    let lineList = spansByLine.get(span.lineNumber);
    if (!lineList) {
      lineList = [];
      spansByLine.set(span.lineNumber, lineList);
    }
    lineList.push(span);

    if (decorationSpans.length < MAX_COS_REF_DECORATIONS) {
      decorationSpans.push(span);
    } else {
      decorationsTruncated = true;
    }

    const existing = objectMap.get(span.objRef);
    if (!existing) {
      objectMap.set(span.objRef, {
        objRef: span.objRef,
        objNum: span.objNum,
        genNum: span.genNum,
        label,
        labelFromSection,
        count: 1,
        firstLine: span.lineNumber,
      });
      return;
    }

    existing.count += 1;
    if (label) {
      if (labelFromSection && !existing.labelFromSection) {
        existing.label = label;
        existing.labelFromSection = true;
      } else if (!existing.label) {
        existing.label = label;
        existing.labelFromSection = labelFromSection;
      }
    }
  };

  const lines = text.split("\n");
  let inStream = false;

  for (let lineIdx = 0; lineIdx < lines.length; lineIdx++) {
    const rawLine = lines[lineIdx] ?? "";
    const line = rawLine.endsWith("\r") ? rawLine.slice(0, -1) : rawLine;
    const trimmed = line.trim();
    const lineNumber = lineIdx + 1;

    if (inStream) {
      if (trimmed === "endstream") {
        inStream = false;
      }
      continue;
    }

    if (trimmed === "stream") {
      inStream = true;
      continue;
    }

    if (!trimmed) continue;

    if (trimmed.startsWith("%")) {
      const sectionLabel = extractSectionCommentLabel(trimmed);
      const commentObjPattern = /\b([1-9]\d*)\s+(\d+)\s+obj\b/g;
      let match = commentObjPattern.exec(line);
      while (match) {
        const objNum = Number.parseInt(match[1] ?? "", 10);
        const genNum = Number.parseInt(match[2] ?? "", 10);
        if (Number.isInteger(objNum) && objNum >= 1 && Number.isInteger(genNum) && genNum >= 0) {
          recordSpan(
            {
              lineNumber,
              startColumn: match.index + 1,
              endColumn: match.index + match[0].length + 1,
              token: match[0],
              objRef: `${objNum} ${genNum} R`,
              objNum,
              genNum,
              kind: "comment",
            },
            sectionLabel,
            sectionLabel !== null,
          );
        }
        match = commentObjPattern.exec(line);
      }
      continue;
    }

    const tokens: TokenSlice[] = [];
    let lastKey: string | null = null;
    let i = 0;

    while (i < line.length) {
      const ch = line.charCodeAt(i);
      if (isWhitespaceChar(ch)) {
        i += 1;
        continue;
      }
      if (ch === 0x25) {
        break;
      }
      if (ch === 0x28) {
        i = readBalancedParenString(line, i);
        tokens.length = 0;
        continue;
      }
      if (ch === 0x3c) {
        if (line.charCodeAt(i + 1) === 0x3c) {
          i += 2;
        } else {
          i = readHexOrAngleEnd(line, i);
        }
        tokens.length = 0;
        continue;
      }
      if (ch === 0x3e) {
        if (line.charCodeAt(i + 1) === 0x3e) {
          i += 2;
          lastKey = null;
        } else {
          i += 1;
        }
        tokens.length = 0;
        continue;
      }
      if (ch === 0x5b || ch === 0x7b || ch === 0x7d) {
        i += 1;
        tokens.length = 0;
        continue;
      }
      if (ch === 0x5d) {
        i += 1;
        tokens.length = 0;
        lastKey = null;
        continue;
      }
      if (ch === 0x2f) {
        const end = readWordEnd(line, i + 1);
        lastKey = line.slice(i, end);
        tokens.length = 0;
        i = end;
        continue;
      }

      const end = readWordEnd(line, i);
      if (end === i) {
        i += 1;
        tokens.length = 0;
        continue;
      }

      const tokenText = line.slice(i, end);
      tokens.push({ text: tokenText, start: i, end });
      if (tokens.length > 3) {
        tokens.shift();
      }
      if (tokens.length === 3) {
        const t0 = tokens[0]!;
        const t1 = tokens[1]!;
        const t2 = tokens[2]!;
        if (
          /^[1-9]\d*$/.test(t0.text) &&
          /^\d+$/.test(t1.text) &&
          (t2.text === "R" || t2.text === "obj")
        ) {
          const objNum = Number.parseInt(t0.text, 10);
          const genNum = Number.parseInt(t1.text, 10);
          if (Number.isInteger(objNum) && objNum >= 1 && Number.isInteger(genNum) && genNum >= 0) {
            recordSpan(
              {
                lineNumber,
                startColumn: t0.start + 1,
                endColumn: t2.end + 1,
                token: line.slice(t0.start, t2.end),
                objRef: `${objNum} ${genNum} R`,
                objNum,
                genNum,
                kind: t2.text === "obj" ? "definition" : "reference",
              },
              lastKey,
              false,
            );
            tokens.length = 0;
          }
        }
      }
      i = end;
    }
  }

  const objects: RawStreamCosObject[] = Array.from(objectMap.values(), (entry) => ({
    objRef: entry.objRef,
    objNum: entry.objNum,
    genNum: entry.genNum,
    label: entry.label,
    count: entry.count,
    firstLine: entry.firstLine,
  }));

  return {
    decorationSpans,
    spansByLine,
    objects,
    decorationsTruncated,
  };
}

export function findCosRefAtPosition(
  parsed: ParsedRawStreamCosRefs,
  lineNumber: number,
  column: number,
): CosRefSpan | undefined {
  const spans = parsed.spansByLine.get(lineNumber);
  if (!spans) return undefined;
  return spans.find((span) => column >= span.startColumn && column <= span.endColumn);
}

export function buildCosRefDecorations(
  spans: readonly CosRefSpan[],
): editor.IModelDeltaDecoration[] {
  return spans.map((span) => ({
    range: {
      startLineNumber: span.lineNumber,
      endLineNumber: span.lineNumber,
      startColumn: span.startColumn,
      endColumn: span.endColumn,
    },
    options: {
      inlineClassName: "zpdf-cos-ref-token",
      hoverMessage: { value: `点击跳转到 COS 对象树：${span.objRef}` },
    },
  }));
}

export function findCosObjectOccurrences(
  parsed: ParsedRawStreamCosRefs,
  objRef: string,
): CosRefSpan[] {
  const results: CosRefSpan[] = [];
  for (const lineSpans of parsed.spansByLine.values()) {
    for (const span of lineSpans) {
      if (span.objRef === objRef) {
        results.push(span);
      }
    }
  }
  return results;
}

export function pickPreferredCosOccurrenceIndex(matches: readonly CosRefSpan[]): number {
  if (matches.length === 0) return -1;
  const defIndex = matches.findIndex((span) => span.kind === "definition");
  if (defIndex >= 0) return defIndex;
  const commentIndex = matches.findIndex((span) => span.kind === "comment");
  if (commentIndex >= 0) return commentIndex;
  return 0;
}

export function buildCosTargetDecorations(
  span: CosRefSpan | undefined,
): editor.IModelDeltaDecoration[] {
  if (!span) return [];
  return [
    {
      range: {
        startLineNumber: span.lineNumber,
        endLineNumber: span.lineNumber,
        startColumn: 1,
        endColumn: span.endColumn,
      },
      options: {
        isWholeLine: true,
        className: "zpdf-cos-target-line",
        linesDecorationsClassName: "zpdf-cos-target-gutter",
        overviewRuler: {
          color: "#0066cc",
          darkColor: "#0a84ff",
          position: OVERVIEW_RULER_FULL,
        },
      },
    },
    {
      range: {
        startLineNumber: span.lineNumber,
        endLineNumber: span.lineNumber,
        startColumn: span.startColumn,
        endColumn: span.endColumn,
      },
      options: {
        inlineClassName: "zpdf-cos-ref-token-active",
      },
    },
  ];
}
