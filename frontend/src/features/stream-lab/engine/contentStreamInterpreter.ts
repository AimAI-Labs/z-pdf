import { STREAM_OP_COMMENTS } from "@/features/workbench/pdfStreamSyntax";

export const LAB_PAGE_WIDTH = 360;
export const LAB_PAGE_HEIGHT = 260;

export type Matrix2D = readonly [number, number, number, number, number, number];

export const IDENTITY_MATRIX: Matrix2D = [1, 0, 0, 1, 0, 0];

export type OpCategory =
  | "graphics-state"
  | "color"
  | "path-build"
  | "path-paint"
  | "clip"
  | "text"
  | "unknown";

export type PdfOperand =
  | { kind: "number"; value: number; raw: string }
  | { kind: "name"; value: string; raw: string }
  | { kind: "string"; value: string; raw: string }
  | { kind: "array"; items: PdfOperand[]; raw: string };

export interface ParsedInstruction {
  index: number;
  lineNumber: number;
  rawLine: string;
  operands: PdfOperand[];
  operator: string;
  category: OpCategory;
  summary: string;
  comment: string;
  depthBefore: number;
  depthAfter: number;
  inTextAfter: boolean;
  error?: string;
}

export interface ClipPathDef {
  id: string;
  d: string;
  fillRule: "nonzero" | "evenodd";
  sourceStep: number;
}

export interface GraphicsState {
  ctm: Matrix2D;
  fillColor: string;
  fillCss: string;
  strokeColor: string;
  strokeCss: string;
  lineWidth: number;
  lineCap: 0 | 1 | 2;
  lineJoin: 0 | 1 | 2;
  dashArray: number[];
  dashPhase: number;
  clipPaths: ClipPathDef[];
  fontName: string;
  fontSize: number;
  charSpace: number;
  wordSpace: number;
  hScale: number;
  leading: number;
  textRenderMode: number;
  textRise: number;
}

export interface PathPrimitive {
  kind: "path";
  id: string;
  d: string;
  fill?: string;
  fillRule: "nonzero" | "evenodd";
  stroke?: string;
  strokeWidth: number;
  lineCap: "butt" | "round" | "square";
  lineJoin: "miter" | "round" | "bevel";
  dashArray?: string;
  dashOffset?: number;
  clipIds: string[];
  sourceStep: number;
}

export interface TextPrimitive {
  kind: "text";
  id: string;
  text: string;
  svgX: number;
  svgY: number;
  svgMatrix: string;
  fontName: string;
  fontSize: number;
  fill?: string;
  stroke?: string;
  strokeWidth: number;
  clipIds: string[];
  sourceStep: number;
}

export type RenderPrimitive = PathPrimitive | TextPrimitive;

export interface PendingPoint {
  x: number;
  y: number;
}

export interface EvaluationResult {
  instructions: ParsedInstruction[];
  executedCount: number;
  primitives: RenderPrimitive[];
  pendingPathD: string;
  pendingPoints: PendingPoint[];
  pendingSubpathCount: number;
  state: GraphicsState;
  stateStack: GraphicsState[];
  inTextObject: boolean;
  textMatrix: Matrix2D;
  textLineMatrix: Matrix2D;
  clipDefs: ClipPathDef[];
  lastNote: string;
  warnings: string[];
}

export function multiplyMatrix(m1: Matrix2D, m2: Matrix2D): Matrix2D {
  const [a1, b1, c1, d1, e1, f1] = m1;
  const [a2, b2, c2, d2, e2, f2] = m2;
  return [
    a1 * a2 + b1 * c2,
    a1 * b2 + b1 * d2,
    c1 * a2 + d1 * c2,
    c1 * b2 + d1 * d2,
    e1 * a2 + f1 * c2 + e2,
    e1 * b2 + f1 * d2 + f2,
  ];
}

export function applyMatrixToPoint(m: Matrix2D, x: number, y: number): { x: number; y: number } {
  return {
    x: m[0] * x + m[2] * y + m[4],
    y: m[1] * x + m[3] * y + m[5],
  };
}

export function invertMatrix(m: Matrix2D): Matrix2D | null {
  const [a, b, c, d, e, f] = m;
  const det = a * d - b * c;
  if (Math.abs(det) < 1e-8) return null;
  const invDet = 1 / det;
  return [
    d * invDet,
    -b * invDet,
    -c * invDet,
    a * invDet,
    (c * f - d * e) * invDet,
    (b * e - a * f) * invDet,
  ];
}

export function pdfPointToSvg(
  x: number,
  y: number,
  pageHeight = LAB_PAGE_HEIGHT,
): { x: number; y: number } {
  return { x, y: pageHeight - y };
}

export function pdfMatrixToSvgTransform(m: Matrix2D): string {
  const [a, b, c, d] = m;
  return `matrix(${fmtNum(a)} ${fmtNum(-b)} ${fmtNum(-c)} ${fmtNum(d)} 0 0)`;
}

export function fmtNum(n: number): string {
  if (!Number.isFinite(n)) return "0";
  const rounded = Math.round(n * 1000) / 1000;
  return Object.is(rounded, -0) ? "0" : String(rounded);
}

function clamp01(n: number): number {
  return Math.min(1, Math.max(0, n));
}

function rgbToCss(r: number, g: number, b: number): string {
  const ri = Math.round(clamp01(r) * 255);
  const gi = Math.round(clamp01(g) * 255);
  const bi = Math.round(clamp01(b) * 255);
  return `rgb(${ri}, ${gi}, ${bi})`;
}

function cmykToCss(c: number, m: number, y: number, k: number): string {
  const c1 = clamp01(c);
  const m1 = clamp01(m);
  const y1 = clamp01(y);
  const k1 = clamp01(k);
  const r = (1 - c1) * (1 - k1);
  const g = (1 - m1) * (1 - k1);
  const b = (1 - y1) * (1 - k1);
  return rgbToCss(r, g, b);
}

function createInitialGraphicsState(): GraphicsState {
  return {
    ctm: [...IDENTITY_MATRIX] as Matrix2D,
    fillColor: "0 g",
    fillCss: "rgb(0, 0, 0)",
    strokeColor: "0 G",
    strokeCss: "rgb(0, 0, 0)",
    lineWidth: 1,
    lineCap: 0,
    lineJoin: 0,
    dashArray: [],
    dashPhase: 0,
    clipPaths: [],
    fontName: "/F1",
    fontSize: 12,
    charSpace: 0,
    wordSpace: 0,
    hScale: 100,
    leading: 0,
    textRenderMode: 0,
    textRise: 0,
  };
}

function cloneGraphicsState(state: GraphicsState): GraphicsState {
  return {
    ...state,
    ctm: [...state.ctm] as Matrix2D,
    dashArray: [...state.dashArray],
    clipPaths: state.clipPaths.map((c) => ({ ...c })),
  };
}

function classifyOperator(op: string): OpCategory {
  if (["q", "Q", "cm", "w", "J", "j", "M", "d", "gs", "ri", "i"].includes(op)) {
    return "graphics-state";
  }
  if (["rg", "RG", "g", "G", "k", "K", "cs", "CS", "sc", "SC", "scn", "SCN"].includes(op)) {
    return "color";
  }
  if (["m", "l", "c", "v", "y", "h", "re"].includes(op)) {
    return "path-build";
  }
  if (["S", "s", "f", "F", "f*", "B", "B*", "b", "b*", "n"].includes(op)) {
    return "path-paint";
  }
  if (["W", "W*"].includes(op)) {
    return "clip";
  }
  if (
    [
      "BT",
      "ET",
      "Tf",
      "Td",
      "TD",
      "Tm",
      "T*",
      "TL",
      "Tc",
      "Tw",
      "Tz",
      "Tr",
      "Ts",
      "Tj",
      "TJ",
      "'",
      '"',
    ].includes(op)
  ) {
    return "text";
  }
  return "unknown";
}

function isWhitespace(ch: number): boolean {
  return ch === 0x20 || ch === 0x09 || ch === 0x0d || ch === 0x0a || ch === 0x0c || ch === 0x00;
}

function isDelimiter(ch: number): boolean {
  return (
    ch === 0x28 || // (
    ch === 0x29 || // )
    ch === 0x3c || // <
    ch === 0x3e || // >
    ch === 0x5b || // [
    ch === 0x5d || // ]
    ch === 0x7b || // {
    ch === 0x7d || // }
    ch === 0x2f || // /
    ch === 0x25 // %
  );
}

type RawToken =
  | { kind: "operand"; operand: PdfOperand; lineNumber: number }
  | { kind: "operator"; value: string; lineNumber: number };

function parseLiteralString(
  src: string,
  start: number,
): { value: string; raw: string; next: number } {
  let depth = 1;
  let i = start + 1;
  let out = "";
  while (i < src.length && depth > 0) {
    const ch = src[i]!;
    if (ch === "\\") {
      const nextCh = src[i + 1];
      if (nextCh === undefined) {
        i += 1;
        break;
      }
      if (nextCh === "n") {
        out += "\n";
        i += 2;
      } else if (nextCh === "r") {
        out += "\r";
        i += 2;
      } else if (nextCh === "t") {
        out += "\t";
        i += 2;
      } else if (nextCh === "\r" || nextCh === "\n") {
        if (nextCh === "\r" && src[i + 2] === "\n") i += 3;
        else i += 2;
      } else if (/[0-7]/.test(nextCh)) {
        const octMatch = src.slice(i + 1, i + 4).match(/^[0-7]{1,3}/);
        const oct = octMatch ? octMatch[0] : nextCh;
        out += String.fromCharCode(Number.parseInt(oct, 8));
        i += 1 + oct.length;
      } else {
        out += nextCh;
        i += 2;
      }
      continue;
    }
    if (ch === "(") {
      depth += 1;
      out += ch;
      i += 1;
      continue;
    }
    if (ch === ")") {
      depth -= 1;
      if (depth > 0) out += ch;
      i += 1;
      continue;
    }
    out += ch;
    i += 1;
  }
  return { value: out, raw: src.slice(start, i), next: i };
}

function parseHexString(src: string, start: number): { value: string; raw: string; next: number } {
  let i = start + 1;
  let hex = "";
  while (i < src.length && src[i] !== ">") {
    const ch = src[i]!;
    if (/[0-9a-fA-F]/.test(ch)) hex += ch;
    i += 1;
  }
  if (i < src.length && src[i] === ">") i += 1;
  if (hex.length % 2 === 1) hex += "0";
  let decoded = "";
  for (let k = 0; k < hex.length; k += 2) {
    decoded += String.fromCharCode(Number.parseInt(hex.slice(k, k + 2), 16));
  }
  return { value: decoded, raw: src.slice(start, i), next: i };
}

function tokenizeContentStream(source: string): RawToken[] {
  const tokens: RawToken[] = [];
  let i = 0;
  let lineNumber = 1;

  const advanceLine = (slice: string) => {
    for (let k = 0; k < slice.length; k += 1) {
      if (slice.charCodeAt(k) === 0x0a) lineNumber += 1;
    }
  };

  function readArray(startLine: number): PdfOperand {
    const startIdx = i;
    i += 1; // skip '['
    const items: PdfOperand[] = [];
    while (i < source.length) {
      const code = source.charCodeAt(i);
      if (isWhitespace(code)) {
        if (code === 0x0a) lineNumber += 1;
        i += 1;
        continue;
      }
      if (code === 0x25) {
        while (i < source.length && source.charCodeAt(i) !== 0x0a) i += 1;
        continue;
      }
      if (code === 0x5d) {
        i += 1;
        break;
      }
      const op = readSingleOperand(startLine);
      if (op) items.push(op);
      else {
        // skip unknown char to avoid infinite loop
        i += 1;
      }
    }
    return { kind: "array", items, raw: source.slice(startIdx, i) };
  }

  function readSingleOperand(currentLine: number): PdfOperand | null {
    const code = source.charCodeAt(i);
    if (code === 0x28) {
      const lit = parseLiteralString(source, i);
      advanceLine(lit.raw);
      i = lit.next;
      return { kind: "string", value: lit.value, raw: lit.raw };
    }
    if (code === 0x3c && source.charCodeAt(i + 1) !== 0x3c) {
      const hex = parseHexString(source, i);
      advanceLine(hex.raw);
      i = hex.next;
      return { kind: "string", value: hex.value, raw: hex.raw };
    }
    if (code === 0x5b) {
      return readArray(currentLine);
    }
    if (code === 0x2f) {
      let end = i + 1;
      while (
        end < source.length &&
        !isWhitespace(source.charCodeAt(end)) &&
        !isDelimiter(source.charCodeAt(end))
      ) {
        end += 1;
      }
      const raw = source.slice(i, end);
      i = end;
      return { kind: "name", value: raw, raw };
    }
    let end = i;
    while (
      end < source.length &&
      !isWhitespace(source.charCodeAt(end)) &&
      !isDelimiter(source.charCodeAt(end))
    ) {
      end += 1;
    }
    if (end === i) return null;
    const raw = source.slice(i, end);
    i = end;
    if (/^[+-]?(?:\d+\.?\d*|\.\d+)$/.test(raw)) {
      return { kind: "number", value: Number(raw), raw };
    }
    return { kind: "name", value: raw, raw };
  }

  while (i < source.length) {
    const code = source.charCodeAt(i);
    if (isWhitespace(code)) {
      if (code === 0x0a) lineNumber += 1;
      i += 1;
      continue;
    }
    if (code === 0x25) {
      while (i < source.length && source.charCodeAt(i) !== 0x0a) i += 1;
      continue;
    }
    const tokenLine = lineNumber;
    if (code === 0x28) {
      const lit = parseLiteralString(source, i);
      advanceLine(lit.raw);
      i = lit.next;
      tokens.push({
        kind: "operand",
        operand: { kind: "string", value: lit.value, raw: lit.raw },
        lineNumber: tokenLine,
      });
      continue;
    }
    if (code === 0x3c) {
      if (source.charCodeAt(i + 1) === 0x3c) {
        let end = i + 2;
        while (end < source.length && !(source[end] === ">" && source[end + 1] === ">")) {
          if (source.charCodeAt(end) === 0x0a) lineNumber += 1;
          end += 1;
        }
        end = Math.min(source.length, end + 2);
        const raw = source.slice(i, end);
        i = end;
        tokens.push({
          kind: "operand",
          operand: { kind: "name", value: raw, raw },
          lineNumber: tokenLine,
        });
        continue;
      }
      const hex = parseHexString(source, i);
      advanceLine(hex.raw);
      i = hex.next;
      tokens.push({
        kind: "operand",
        operand: { kind: "string", value: hex.value, raw: hex.raw },
        lineNumber: tokenLine,
      });
      continue;
    }
    if (code === 0x5b) {
      const arr = readArray(tokenLine);
      tokens.push({ kind: "operand", operand: arr, lineNumber: tokenLine });
      continue;
    }
    if (code === 0x2f) {
      let end = i + 1;
      while (
        end < source.length &&
        !isWhitespace(source.charCodeAt(end)) &&
        !isDelimiter(source.charCodeAt(end))
      ) {
        end += 1;
      }
      const raw = source.slice(i, end);
      i = end;
      tokens.push({
        kind: "operand",
        operand: { kind: "name", value: raw, raw },
        lineNumber: tokenLine,
      });
      continue;
    }

    let end = i;
    while (
      end < source.length &&
      !isWhitespace(source.charCodeAt(end)) &&
      !isDelimiter(source.charCodeAt(end))
    ) {
      end += 1;
    }
    if (end === i) {
      i += 1;
      continue;
    }
    const word = source.slice(i, end);
    i = end;
    if (/^[+-]?(?:\d+\.?\d*|\.\d+)$/.test(word)) {
      tokens.push({
        kind: "operand",
        operand: { kind: "number", value: Number(word), raw: word },
        lineNumber: tokenLine,
      });
    } else {
      tokens.push({
        kind: "operator",
        value: word,
        lineNumber: tokenLine,
      });
    }
  }

  return tokens;
}

function numArg(operands: PdfOperand[], idx: number): number | null {
  const op = operands[idx];
  return op && op.kind === "number" ? op.value : null;
}

function strArg(operands: PdfOperand[], idx: number): string | null {
  const op = operands[idx];
  return op && op.kind === "string" ? op.value : null;
}

function nameArg(operands: PdfOperand[], idx: number): string | null {
  const op = operands[idx];
  return op && op.kind === "name" ? op.value : null;
}

function arrayNumbers(operands: PdfOperand[], idx: number): number[] | null {
  const op = operands[idx];
  if (!op || op.kind !== "array") return null;
  const nums: number[] = [];
  for (const item of op.items) {
    if (item.kind !== "number") return null;
    nums.push(item.value);
  }
  return nums;
}

function toLineCap(val: number): 0 | 1 | 2 {
  if (val === 1) return 1;
  if (val === 2) return 2;
  return 0;
}

function toLineJoin(val: number): 0 | 1 | 2 {
  if (val === 1) return 1;
  if (val === 2) return 2;
  return 0;
}

function svgLineCap(val: 0 | 1 | 2): "butt" | "round" | "square" {
  if (val === 1) return "round";
  if (val === 2) return "square";
  return "butt";
}

function svgLineJoin(val: 0 | 1 | 2): "miter" | "round" | "bevel" {
  if (val === 1) return "round";
  if (val === 2) return "bevel";
  return "miter";
}

export function parseContentStream(source: string): ParsedInstruction[] {
  const tokens = tokenizeContentStream(source);
  const instructions: ParsedInstruction[] = [];
  let operandBuffer: PdfOperand[] = [];
  let stackDepth = 0;
  let inText = false;

  for (const token of tokens) {
    if (token.kind === "operand") {
      operandBuffer.push(token.operand);
      continue;
    }

    const op = token.value;
    const rawParts = [...operandBuffer.map((o) => o.raw), op];
    const depthBefore = stackDepth;
    if (op === "q") stackDepth += 1;
    else if (op === "Q") stackDepth = Math.max(0, stackDepth - 1);

    if (op === "BT") inText = true;
    else if (op === "ET") inText = false;

    instructions.push({
      index: instructions.length,
      lineNumber: token.lineNumber,
      rawLine: rawParts.join(" "),
      operands: operandBuffer,
      operator: op,
      category: classifyOperator(op),
      summary: rawParts.join(" "),
      comment: STREAM_OP_COMMENTS[op] ?? "自定义或扩展 PDF 操作符",
      depthBefore,
      depthAfter: stackDepth,
      inTextAfter: inText,
    });
    operandBuffer = [];
  }

  if (operandBuffer.length > 0) {
    const raw = operandBuffer.map((o) => o.raw).join(" ");
    instructions.push({
      index: instructions.length,
      lineNumber: tokens[tokens.length - 1]?.lineNumber ?? 1,
      rawLine: raw,
      operands: operandBuffer,
      operator: "?",
      category: "unknown",
      summary: raw,
      comment: "末尾存在未绑定操作符的孤立操作数",
      depthBefore: stackDepth,
      depthAfter: stackDepth,
      inTextAfter: inText,
      error: "操作数末尾缺少操作符",
    });
  }

  return instructions;
}

export function evaluateContentStream(source: string, stepLimit?: number): EvaluationResult {
  const instructions = parseContentStream(source);
  const limit =
    stepLimit === undefined
      ? instructions.length
      : Math.max(0, Math.min(stepLimit, instructions.length));

  let state = createInitialGraphicsState();
  const stateStack: GraphicsState[] = [];
  const primitives: RenderPrimitive[] = [];
  const clipDefs: ClipPathDef[] = [];
  const warnings: string[] = [];

  let inTextObject = false;
  let textMatrix: Matrix2D = [...IDENTITY_MATRIX] as Matrix2D;
  let textLineMatrix: Matrix2D = [...IDENTITY_MATRIX] as Matrix2D;

  interface PathSegment {
    svgCmd: string;
  }

  let pathSegments: PathSegment[] = [];
  let pendingPoints: PendingPoint[] = [];
  let pendingSubpathCount = 0;
  let subpathStartSvg: { x: number; y: number } | null = null;
  let currentSvgPt: { x: number; y: number } | null = null;
  let pendingClipRule: "nonzero" | "evenodd" | null = null;
  let lastNote = "初始图形状态：CTM 为单位矩阵，原点 (0, 0) 位于页面左下角。";

  const clearPath = () => {
    pathSegments = [];
    pendingPoints = [];
    pendingSubpathCount = 0;
    subpathStartSvg = null;
    currentSvgPt = null;
    pendingClipRule = null;
  };

  const buildPathD = () => pathSegments.map((s) => s.svgCmd).join(" ");

  const toGlobalSvg = (lx: number, ly: number) => {
    const pdfPt = applyMatrixToPoint(state.ctm, lx, ly);
    return pdfPointToSvg(pdfPt.x, pdfPt.y);
  };

  const commitClipIfNeeded = (stepIdx: number) => {
    if (!pendingClipRule || pathSegments.length === 0) return;
    const id = `lab-clip-${clipDefs.length + 1}`;
    const def: ClipPathDef = {
      id,
      d: buildPathD(),
      fillRule: pendingClipRule,
      sourceStep: stepIdx,
    };
    clipDefs.push(def);
    state.clipPaths = [...state.clipPaths, def];
    pendingClipRule = null;
  };

  const emitPath = (
    stepIdx: number,
    options: {
      close?: boolean;
      fill?: boolean;
      stroke?: boolean;
      fillRule?: "nonzero" | "evenodd";
    },
  ) => {
    if (options.close && pathSegments.length > 0) {
      pathSegments.push({ svgCmd: "Z" });
    }
    const d = buildPathD();
    if (d && (options.fill || options.stroke)) {
      primitives.push({
        kind: "path",
        id: `prim-path-${primitives.length + 1}`,
        d,
        fill: options.fill ? state.fillCss : undefined,
        fillRule: options.fillRule ?? "nonzero",
        stroke: options.stroke ? state.strokeCss : undefined,
        strokeWidth: state.lineWidth,
        lineCap: svgLineCap(state.lineCap),
        lineJoin: svgLineJoin(state.lineJoin),
        dashArray: state.dashArray.length > 0 ? state.dashArray.map(fmtNum).join(" ") : undefined,
        dashOffset: state.dashArray.length > 0 ? state.dashPhase : undefined,
        clipIds: state.clipPaths.map((c) => c.id),
        sourceStep: stepIdx,
      });
    }
    commitClipIfNeeded(stepIdx);
    clearPath();
  };

  const drawTextRun = (stepIdx: number, text: string) => {
    const combined = multiplyMatrix(textMatrix, state.ctm);
    const originSvg = pdfPointToSvg(combined[4], combined[5]);
    const renderStroke = state.textRenderMode === 1 || state.textRenderMode === 2;
    const renderFill = state.textRenderMode === 0 || state.textRenderMode === 2;
    primitives.push({
      kind: "text",
      id: `prim-text-${primitives.length + 1}`,
      text,
      svgX: originSvg.x,
      svgY: originSvg.y,
      svgMatrix: pdfMatrixToSvgTransform(combined),
      fontName: state.fontName,
      fontSize: state.fontSize,
      fill: renderFill ? state.fillCss : undefined,
      stroke: renderStroke ? state.strokeCss : undefined,
      strokeWidth: Math.max(0.5, state.lineWidth * 0.6),
      clipIds: state.clipPaths.map((c) => c.id),
      sourceStep: stepIdx,
    });

    const approxGlyphWidth = state.fontSize * 0.52;
    const advance =
      text.length * approxGlyphWidth * (state.hScale / 100) +
      Math.max(0, text.length - 1) * state.charSpace;
    textMatrix = multiplyMatrix([1, 0, 0, 1, advance, 0], textMatrix);
  };

  for (let idx = 0; idx < limit; idx += 1) {
    const ins = instructions[idx]!;
    const { operator: op, operands } = ins;

    if (ins.error) {
      warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
      lastNote = `第 ${ins.lineNumber} 行存在语法问题：${ins.error}`;
      continue;
    }

    switch (op) {
      case "q": {
        stateStack.push(cloneGraphicsState(state));
        lastNote = `压入图形状态栈（当前栈深 ${stateStack.length}）：保存 CTM、颜色、线宽与裁剪区。`;
        break;
      }
      case "Q": {
        const popped = stateStack.pop();
        if (!popped) {
          const msg = `第 ${ins.lineNumber} 行：图形状态栈已空，多余的 Q 被忽略`;
          warnings.push(msg);
          ins.error = "状态栈下溢（缺少配对 q）";
          lastNote = msg;
        } else {
          state = popped;
          lastNote = `弹出并恢复栈顶图形状态（剩余栈深 ${stateStack.length}）。`;
        }
        break;
      }
      case "cm": {
        const a = numArg(operands, 0);
        const b = numArg(operands, 1);
        const c = numArg(operands, 2);
        const d = numArg(operands, 3);
        const e = numArg(operands, 4);
        const f = numArg(operands, 5);
        if ([a, b, c, d, e, f].some((v) => v === null)) {
          ins.error = "cm 需要 6 个数值参数 [a b c d e f]";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          const m: Matrix2D = [a!, b!, c!, d!, e!, f!];
          state.ctm = multiplyMatrix(m, state.ctm);
          lastNote = `将变换矩阵 [${[a, b, c, d, e, f].map((v) => fmtNum(v!)).join(" ")}] 左乘到当前 CTM。`;
        }
        break;
      }
      case "w": {
        const lw = numArg(operands, 0);
        if (lw === null || lw < 0) {
          ins.error = "w 需要非负线宽数值";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.lineWidth = lw;
          lastNote = `设置描边线宽为 ${fmtNum(lw)} pt。`;
        }
        break;
      }
      case "J": {
        const cap = numArg(operands, 0);
        if (cap === null) {
          ins.error = "J 需要端点编号 0/1/2";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.lineCap = toLineCap(cap);
          lastNote = `设置端点样式为 ${state.lineCap}。`;
        }
        break;
      }
      case "j": {
        const join = numArg(operands, 0);
        if (join === null) {
          ins.error = "j 需要连接处编号 0/1/2";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.lineJoin = toLineJoin(join);
          lastNote = `设置路径拐角连接样式为 ${state.lineJoin}。`;
        }
        break;
      }
      case "d": {
        const arr = arrayNumbers(operands, 0);
        const phase = numArg(operands, 1);
        if (!arr || phase === null) {
          ins.error = "d 需要 [虚线数组] 与相位数值";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.dashArray = arr;
          state.dashPhase = phase;
          lastNote =
            arr.length === 0
              ? "恢复为实线描边（[] 0 d）。"
              : `设置虚线模式 [${arr.map(fmtNum).join(" ")}]，起始相位 ${fmtNum(phase)}。`;
        }
        break;
      }
      case "rg": {
        const r = numArg(operands, 0);
        const g = numArg(operands, 1);
        const b = numArg(operands, 2);
        if (r === null || g === null || b === null) {
          ins.error = "rg 需要 3 个 RGB 分量 [0..1]";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.fillColor = `${fmtNum(r)} ${fmtNum(g)} ${fmtNum(b)} rg`;
          state.fillCss = rgbToCss(r, g, b);
          lastNote = `设置填充颜色为 RGB(${fmtNum(r)}, ${fmtNum(g)}, ${fmtNum(b)})。`;
        }
        break;
      }
      case "RG": {
        const r = numArg(operands, 0);
        const g = numArg(operands, 1);
        const b = numArg(operands, 2);
        if (r === null || g === null || b === null) {
          ins.error = "RG 需要 3 个 RGB 分量 [0..1]";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.strokeColor = `${fmtNum(r)} ${fmtNum(g)} ${fmtNum(b)} RG`;
          state.strokeCss = rgbToCss(r, g, b);
          lastNote = `设置描边颜色为 RGB(${fmtNum(r)}, ${fmtNum(g)}, ${fmtNum(b)})。`;
        }
        break;
      }
      case "g": {
        const gray = numArg(operands, 0);
        if (gray === null) {
          ins.error = "g 需要灰度值 [0..1]";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.fillColor = `${fmtNum(gray)} g`;
          state.fillCss = rgbToCss(gray, gray, gray);
          lastNote = `设置填充灰度为 ${fmtNum(gray)}。`;
        }
        break;
      }
      case "G": {
        const gray = numArg(operands, 0);
        if (gray === null) {
          ins.error = "G 需要灰度值 [0..1]";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.strokeColor = `${fmtNum(gray)} G`;
          state.strokeCss = rgbToCss(gray, gray, gray);
          lastNote = `设置描边灰度为 ${fmtNum(gray)}。`;
        }
        break;
      }
      case "k": {
        const c = numArg(operands, 0);
        const m = numArg(operands, 1);
        const y = numArg(operands, 2);
        const k = numArg(operands, 3);
        if (c === null || m === null || y === null || k === null) {
          ins.error = "k 需要 4 个 CMYK 分量 [0..1]";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.fillColor = `${fmtNum(c)} ${fmtNum(m)} ${fmtNum(y)} ${fmtNum(k)} k`;
          state.fillCss = cmykToCss(c, m, y, k);
          lastNote = `设置 CMYK 填充颜色 (${fmtNum(c)}, ${fmtNum(m)}, ${fmtNum(y)}, ${fmtNum(k)})。`;
        }
        break;
      }
      case "K": {
        const c = numArg(operands, 0);
        const m = numArg(operands, 1);
        const y = numArg(operands, 2);
        const k = numArg(operands, 3);
        if (c === null || m === null || y === null || k === null) {
          ins.error = "K 需要 4 个 CMYK 分量 [0..1]";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.strokeColor = `${fmtNum(c)} ${fmtNum(m)} ${fmtNum(y)} ${fmtNum(k)} K`;
          state.strokeCss = cmykToCss(c, m, y, k);
          lastNote = `设置 CMYK 描边颜色 (${fmtNum(c)}, ${fmtNum(m)}, ${fmtNum(y)}, ${fmtNum(k)})。`;
        }
        break;
      }
      case "m": {
        const x = numArg(operands, 0);
        const y = numArg(operands, 1);
        if (x === null || y === null) {
          ins.error = "m 需要 2 个坐标参数 x y";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          const p = toGlobalSvg(x, y);
          pathSegments.push({ svgCmd: `M ${fmtNum(p.x)} ${fmtNum(p.y)}` });
          pendingPoints.push(p);
          subpathStartSvg = p;
          currentSvgPt = p;
          pendingSubpathCount += 1;
          lastNote = `开启新子路径并移动画笔到局部 (${fmtNum(x)}, ${fmtNum(y)})（仅构建路径，尚未落墨）。`;
        }
        break;
      }
      case "l": {
        const x = numArg(operands, 0);
        const y = numArg(operands, 1);
        if (x === null || y === null) {
          ins.error = "l 需要 2 个坐标参数 x y";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          const p = toGlobalSvg(x, y);
          if (pathSegments.length === 0) {
            pathSegments.push({ svgCmd: `M ${fmtNum(p.x)} ${fmtNum(p.y)}` });
            subpathStartSvg = p;
            pendingSubpathCount += 1;
          } else {
            pathSegments.push({ svgCmd: `L ${fmtNum(p.x)} ${fmtNum(p.y)}` });
          }
          pendingPoints.push(p);
          currentSvgPt = p;
          lastNote = `向路径追加线段到 (${fmtNum(x)}, ${fmtNum(y)})（待 S/f/B 指令绘制）。`;
        }
        break;
      }
      case "c": {
        const x1 = numArg(operands, 0);
        const y1 = numArg(operands, 1);
        const x2 = numArg(operands, 2);
        const y2 = numArg(operands, 3);
        const x3 = numArg(operands, 4);
        const y3 = numArg(operands, 5);
        if ([x1, y1, x2, y2, x3, y3].some((v) => v === null)) {
          ins.error = "c 需要 6 个坐标参数 x1 y1 x2 y2 x3 y3";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          const p1 = toGlobalSvg(x1!, y1!);
          const p2 = toGlobalSvg(x2!, y2!);
          const p3 = toGlobalSvg(x3!, y3!);
          pathSegments.push({
            svgCmd: `C ${fmtNum(p1.x)} ${fmtNum(p1.y)} ${fmtNum(p2.x)} ${fmtNum(p2.y)} ${fmtNum(p3.x)} ${fmtNum(p3.y)}`,
          });
          pendingPoints.push(p3);
          currentSvgPt = p3;
          lastNote = `追加三次贝塞尔曲线至终点 (${fmtNum(x3!)}, ${fmtNum(y3!)})。`;
        }
        break;
      }
      case "v": {
        const x2 = numArg(operands, 0);
        const y2 = numArg(operands, 1);
        const x3 = numArg(operands, 2);
        const y3 = numArg(operands, 3);
        if ([x2, y2, x3, y3].some((v) => v === null)) {
          ins.error = "v 需要 4 个参数 x2 y2 x3 y3";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          const p1 = currentSvgPt ?? { x: 0, y: LAB_PAGE_HEIGHT };
          const p2 = toGlobalSvg(x2!, y2!);
          const p3 = toGlobalSvg(x3!, y3!);
          pathSegments.push({
            svgCmd: `C ${fmtNum(p1.x)} ${fmtNum(p1.y)} ${fmtNum(p2.x)} ${fmtNum(p2.y)} ${fmtNum(p3.x)} ${fmtNum(p3.y)}`,
          });
          pendingPoints.push(p3);
          currentSvgPt = p3;
          lastNote = `追加首控制点与起点重合的贝塞尔曲线至 (${fmtNum(x3!)}, ${fmtNum(y3!)})。`;
        }
        break;
      }
      case "y": {
        const x1 = numArg(operands, 0);
        const y1 = numArg(operands, 1);
        const x3 = numArg(operands, 2);
        const y3 = numArg(operands, 3);
        if ([x1, y1, x3, y3].some((v) => v === null)) {
          ins.error = "y 需要 4 个参数 x1 y1 x3 y3";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          const p1 = toGlobalSvg(x1!, y1!);
          const p3 = toGlobalSvg(x3!, y3!);
          pathSegments.push({
            svgCmd: `C ${fmtNum(p1.x)} ${fmtNum(p1.y)} ${fmtNum(p3.x)} ${fmtNum(p3.y)} ${fmtNum(p3.x)} ${fmtNum(p3.y)}`,
          });
          pendingPoints.push(p3);
          currentSvgPt = p3;
          lastNote = `追加末控制点与终点重合的贝塞尔曲线至 (${fmtNum(x3!)}, ${fmtNum(y3!)})。`;
        }
        break;
      }
      case "h": {
        if (pathSegments.length > 0) {
          pathSegments.push({ svgCmd: "Z" });
          currentSvgPt = subpathStartSvg;
          lastNote = "闭合当前子路径（连回起点），但尚未执行填充或描边。";
        }
        break;
      }
      case "re": {
        const x = numArg(operands, 0);
        const y = numArg(operands, 1);
        const w = numArg(operands, 2);
        const h = numArg(operands, 3);
        if ([x, y, w, h].some((v) => v === null)) {
          ins.error = "re 需要 4 个参数 x y width height";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          const p1 = toGlobalSvg(x!, y!);
          const p2 = toGlobalSvg(x! + w!, y!);
          const p3 = toGlobalSvg(x! + w!, y! + h!);
          const p4 = toGlobalSvg(x!, y! + h!);
          pathSegments.push(
            { svgCmd: `M ${fmtNum(p1.x)} ${fmtNum(p1.y)}` },
            { svgCmd: `L ${fmtNum(p2.x)} ${fmtNum(p2.y)}` },
            { svgCmd: `L ${fmtNum(p3.x)} ${fmtNum(p3.y)}` },
            { svgCmd: `L ${fmtNum(p4.x)} ${fmtNum(p4.y)}` },
            { svgCmd: "Z" },
          );
          pendingPoints.push(p1, p2, p3, p4);
          subpathStartSvg = p1;
          currentSvgPt = p1;
          pendingSubpathCount += 1;
          lastNote = `构建矩形闭合子路径 (${fmtNum(x!)}, ${fmtNum(y!)}, ${fmtNum(w!)}×${fmtNum(h!)})，等待绘制指令。`;
        }
        break;
      }
      case "W": {
        pendingClipRule = "nonzero";
        lastNote = "标记当前路径为非零环绕裁剪路径，将在随后的路径终止符（如 n/S/f）生效。";
        break;
      }
      case "W*": {
        pendingClipRule = "evenodd";
        lastNote = "标记当前路径为奇偶规则裁剪路径，将在随后的路径终止符（如 n/S/f）生效。";
        break;
      }
      case "S": {
        emitPath(idx, { stroke: true });
        lastNote = "执行 S：描边当前已构建的路径并清空当前路径缓冲。";
        break;
      }
      case "s": {
        emitPath(idx, { close: true, stroke: true });
        lastNote = "执行 s：自动闭合子路径并描边绘制。";
        break;
      }
      case "f":
      case "F": {
        emitPath(idx, { fill: true, fillRule: "nonzero" });
        lastNote = `执行 ${op}：使用非零环绕规则（Non-Zero）填充路径。`;
        break;
      }
      case "f*": {
        emitPath(idx, { fill: true, fillRule: "evenodd" });
        lastNote = "执行 f*：使用奇偶规则（Even-Odd）填充路径，交叉重叠奇数次才填充。";
        break;
      }
      case "B": {
        emitPath(idx, { fill: true, stroke: true, fillRule: "nonzero" });
        lastNote = "执行 B：先按非零规则填充，再叠加描边边框。";
        break;
      }
      case "B*": {
        emitPath(idx, { fill: true, stroke: true, fillRule: "evenodd" });
        lastNote = "执行 B*：先按奇偶规则填充，再叠加描边边框。";
        break;
      }
      case "b": {
        emitPath(idx, { close: true, fill: true, stroke: true, fillRule: "nonzero" });
        lastNote = "执行 b：闭合并按非零规则填充后描边。";
        break;
      }
      case "b*": {
        emitPath(idx, { close: true, fill: true, stroke: true, fillRule: "evenodd" });
        lastNote = "执行 b*：闭合并按奇偶规则填充后描边。";
        break;
      }
      case "n": {
        const hadClip = pendingClipRule !== null;
        emitPath(idx, {});
        lastNote = hadClip
          ? "执行 n：结束路径不填充不描边，正式提交刚刚标记的裁剪区（W n）。"
          : "执行 n：结束并清空当前路径（不进行填充或描边）。";
        break;
      }
      case "BT": {
        inTextObject = true;
        textMatrix = [...IDENTITY_MATRIX] as Matrix2D;
        textLineMatrix = [...IDENTITY_MATRIX] as Matrix2D;
        lastNote = "开始文本对象块 BT：重置文本矩阵 Tm 与行矩阵 Tlm 为单位矩阵。";
        break;
      }
      case "ET": {
        inTextObject = false;
        lastNote = "结束文本对象块 ET（注意：BT/ET 不自动压/弹图形状态栈）。";
        break;
      }
      case "Tf": {
        const font = nameArg(operands, 0);
        const size = numArg(operands, 1);
        if (!font || size === null) {
          ins.error = "Tf 需要字体名 /F1 与字号数值";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.fontName = font;
          state.fontSize = size;
          lastNote = `选定字体资源 ${font}，字号 ${fmtNum(size)} pt。`;
        }
        break;
      }
      case "TL": {
        const leading = numArg(operands, 0);
        if (leading !== null) {
          state.leading = leading;
          lastNote = `设置文本行距 Leading 为 ${fmtNum(leading)} pt。`;
        }
        break;
      }
      case "Tc": {
        const tc = numArg(operands, 0);
        if (tc !== null) {
          state.charSpace = tc;
          lastNote = `设置字符间距 Tc = ${fmtNum(tc)} pt。`;
        }
        break;
      }
      case "Tw": {
        const tw = numArg(operands, 0);
        if (tw !== null) {
          state.wordSpace = tw;
          lastNote = `设置单词空格间距 Tw = ${fmtNum(tw)} pt。`;
        }
        break;
      }
      case "Tz": {
        const tz = numArg(operands, 0);
        if (tz !== null) {
          state.hScale = tz;
          lastNote = `设置文本水平缩放为 ${fmtNum(tz)}%。`;
        }
        break;
      }
      case "Tr": {
        const tr = numArg(operands, 0);
        if (tr !== null) {
          state.textRenderMode = tr;
          lastNote = `设置文本渲染模式 Tr = ${tr}（0=填充 1=描边 2=填充+描边 3=不可见）。`;
        }
        break;
      }
      case "Ts": {
        const ts = numArg(operands, 0);
        if (ts !== null) {
          state.textRise = ts;
          lastNote = `设置文本基线偏移 Ts = ${fmtNum(ts)} pt。`;
        }
        break;
      }
      case "Td": {
        const tx = numArg(operands, 0);
        const ty = numArg(operands, 1);
        if (tx === null || ty === null) {
          ins.error = "Td 需要位移参数 tx ty";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          textLineMatrix = multiplyMatrix([1, 0, 0, 1, tx, ty], textLineMatrix);
          textMatrix = [...textLineMatrix] as Matrix2D;
          lastNote = `相对当前行起点平移 (${fmtNum(tx)}, ${fmtNum(ty)}) pt。`;
        }
        break;
      }
      case "TD": {
        const tx = numArg(operands, 0);
        const ty = numArg(operands, 1);
        if (tx === null || ty === null) {
          ins.error = "TD 需要位移参数 tx ty";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          state.leading = -ty;
          textLineMatrix = multiplyMatrix([1, 0, 0, 1, tx, ty], textLineMatrix);
          textMatrix = [...textLineMatrix] as Matrix2D;
          lastNote = `平移 (${fmtNum(tx)}, ${fmtNum(ty)}) pt，并同步设置行距 TL = ${fmtNum(-ty)}。`;
        }
        break;
      }
      case "Tm": {
        const a = numArg(operands, 0);
        const b = numArg(operands, 1);
        const c = numArg(operands, 2);
        const d = numArg(operands, 3);
        const e = numArg(operands, 4);
        const f = numArg(operands, 5);
        if ([a, b, c, d, e, f].some((v) => v === null)) {
          ins.error = "Tm 需要 6 个矩阵参数 [a b c d e f]";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          textMatrix = [a!, b!, c!, d!, e!, f!];
          textLineMatrix = [...textMatrix] as Matrix2D;
          lastNote = `直接替换文本矩阵 Tm 与行矩阵为 [${[a, b, c, d, e, f].map((v) => fmtNum(v!)).join(" ")}]。`;
        }
        break;
      }
      case "T*": {
        textLineMatrix = multiplyMatrix([1, 0, 0, 1, 0, -state.leading], textLineMatrix);
        textMatrix = [...textLineMatrix] as Matrix2D;
        lastNote = `换行 T*：向下移动行距 ${fmtNum(state.leading)} pt。`;
        break;
      }
      case "Tj": {
        const text = strArg(operands, 0);
        if (text === null) {
          ins.error = "Tj 需要字符串参数 (...) 或 <...>";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          if (!inTextObject) {
            warnings.push(`第 ${ins.lineNumber} 行：Tj 通常应在 BT ... ET 文本块内执行`);
          }
          drawTextRun(idx, text);
          lastNote = `在当前文本矩阵位置绘制字符串 "${text}"。`;
        }
        break;
      }
      case "TJ": {
        const arr = operands[0];
        if (!arr || arr.kind !== "array") {
          ins.error = "TJ 需要包含字符串与偏移值的数组 [...]";
          warnings.push(`第 ${ins.lineNumber} 行：${ins.error}`);
        } else {
          let pieceCount = 0;
          for (const item of arr.items) {
            if (item.kind === "string") {
              drawTextRun(idx, item.value);
              pieceCount += 1;
            } else if (item.kind === "number") {
              // PDF 规范：正值向左收紧，负值向右拉开；单位为字号的 1/1000
              const delta = -(item.value / 1000) * state.fontSize * (state.hScale / 100);
              textMatrix = multiplyMatrix([1, 0, 0, 1, delta, 0], textMatrix);
            }
          }
          lastNote = `按 TJ 数组逐段排版绘制 ${pieceCount} 组字符并应用千分字距调整。`;
        }
        break;
      }
      case "'": {
        const text = strArg(operands, 0);
        if (text !== null) {
          textLineMatrix = multiplyMatrix([1, 0, 0, 1, 0, -state.leading], textLineMatrix);
          textMatrix = [...textLineMatrix] as Matrix2D;
          drawTextRun(idx, text);
          lastNote = `换行并绘制文本 "${text}"。`;
        }
        break;
      }
      case '"': {
        const aw = numArg(operands, 0);
        const ac = numArg(operands, 1);
        const text = strArg(operands, 2);
        if (aw !== null && ac !== null && text !== null) {
          state.wordSpace = aw;
          state.charSpace = ac;
          textLineMatrix = multiplyMatrix([1, 0, 0, 1, 0, -state.leading], textLineMatrix);
          textMatrix = [...textLineMatrix] as Matrix2D;
          drawTextRun(idx, text);
          lastNote = `更新词/字间距、换行并绘制 "${text}"。`;
        }
        break;
      }
      default: {
        lastNote = `执行操作符 ${op}（${STREAM_OP_COMMENTS[op] ?? "本沙盒仅记录该指令，不产生直接像素"}）。`;
      }
    }
  }

  return {
    instructions,
    executedCount: limit,
    primitives,
    pendingPathD: buildPathD(),
    pendingPoints,
    pendingSubpathCount,
    state,
    stateStack,
    inTextObject,
    textMatrix,
    textLineMatrix,
    clipDefs,
    lastNote,
    warnings,
  };
}
