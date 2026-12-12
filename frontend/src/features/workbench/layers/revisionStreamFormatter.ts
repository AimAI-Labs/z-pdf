import {
  annotateDictionaryLine,
  findStructureComment,
  formatContentStreamBody,
  isDelimiterChar,
  isWhitespaceChar,
  looksLikePlainContentStream,
} from "../pdfStreamSyntax";

export interface RevisionStreamFormatOptions {
  annotated: boolean;
  formatted: boolean;
  escapeBinary?: boolean;
}

const BYTE_TEXT = Array.from({ length: 256 }, (_, byte) => {
  if (byte === 0x5c) return "\\\\";
  if (byte === 9 || byte === 10 || (byte >= 32 && byte <= 126)) return String.fromCharCode(byte);
  return `\\x${byte.toString(16).padStart(2, "0").toUpperCase()}`;
});

function escapeBytes(bytes: Uint8Array, start: number, end: number): string {
  let text = "";
  for (const byte of bytes.subarray(start, end)) text += BYTE_TEXT[byte];
  return text;
}

function escapeBytesNormalized(bytes: Uint8Array, start: number, end: number): string {
  const parts: string[] = [];
  for (let i = start; i < end; i++) {
    const byte = bytes[i]!;
    if (byte === 0x0d) {
      if (i + 1 < end && bytes[i + 1] === 0x0a) {
        continue;
      }
      parts.push("\n");
      continue;
    }
    parts.push(BYTE_TEXT[byte]!);
  }
  return parts.join("");
}

function annotateRawLineEnding(line: string): string {
  const match = line.match(/^([\s\S]*?)((?:\\x0D)?\n?)$/);
  if (!match) return annotateDictionaryLine(line);
  const body = match[1] ?? "";
  const ending = match[2] ?? "";
  const annotatedBody = annotateDictionaryLine(body);
  return annotatedBody === body ? line : `${annotatedBody}${ending}`;
}

function formatAnnotatedRawBytes(bytes: Uint8Array, start: number, end: number): string {
  const output = [`% 文件字节偏移 [${start}, ${end})\n`];
  let lineStart = start;
  let startsOnLineBoundary =
    start === 0 || bytes[start - 1] === 10 || (bytes[start - 1] === 13 && bytes[start] !== 10);
  let inStream = false;
  let streamLines: string[] = [];

  function flushStreamBuffer() {
    if (streamLines.length === 0) return;
    const rawBody = streamLines.join("");
    streamLines = [];
    if (looksLikePlainContentStream(rawBody)) {
      output.push(formatContentStreamBody(rawBody, { formatted: false, annotated: true }));
    } else {
      output.push(rawBody);
    }
  }

  function appendLine(lineEnd: number, endsOnLineBoundary: boolean) {
    const line = escapeBytes(bytes, lineStart, lineEnd);
    const token = line.replace(/(?:\\x0D)?\n?$/, "").trim();

    if (inStream) {
      if (startsOnLineBoundary && endsOnLineBoundary && token === "endstream") {
        inStream = false;
        flushStreamBuffer();
        const hint = findStructureComment(token);
        if (hint) output.push(`% ${hint}\n`);
        output.push(line);
      } else {
        streamLines.push(line);
      }
      lineStart = lineEnd;
      startsOnLineBoundary = true;
      return;
    }

    if (startsOnLineBoundary && endsOnLineBoundary) {
      const hint = findStructureComment(token);
      if (hint) output.push(`% ${hint}\n`);
      if (token === "stream") {
        inStream = true;
        output.push(line);
        lineStart = lineEnd;
        startsOnLineBoundary = true;
        return;
      }
    }

    output.push(annotateRawLineEnding(line));
    lineStart = lineEnd;
    startsOnLineBoundary = true;
  }

  for (let offset = start; offset < end; offset++) {
    if (bytes[offset] === 10) {
      appendLine(offset + 1, true);
    } else if (bytes[offset] === 13 && bytes[offset + 1] !== 10) {
      appendLine(offset + 1, true);
      if (inStream) {
        streamLines.push("\n");
      } else {
        output.push("\n");
      }
    }
  }
  if (lineStart < end) {
    appendLine(end, end === bytes.length || bytes[end] === 10 || bytes[end] === 13);
  }
  if (inStream && streamLines.length > 0) {
    output.push(...streamLines);
  }
  return output.join("");
}

type Segment = { kind: "structure" | "stream"; text: string };

function splitStructureAndStreams(normalizedText: string): Segment[] {
  const segments: Segment[] = [];
  const lines = normalizedText.split("\n");
  let structureLines: string[] = [];
  let streamLines: string[] = [];
  let inStream = false;

  const flushStructure = () => {
    if (structureLines.length === 0) return;
    segments.push({ kind: "structure", text: structureLines.join("\n") });
    structureLines = [];
  };

  for (let idx = 0; idx < lines.length; idx++) {
    const line = lines[idx]!;
    const trimmed = line.trim();

    if (!inStream) {
      if (trimmed === "stream") {
        structureLines.push(line);
        flushStructure();
        inStream = true;
        streamLines = [];
        continue;
      }
      // Handle compact ">>stream" on the same line
      if (/>>\s*stream$/.test(trimmed)) {
        const splitPos = line.lastIndexOf("stream");
        structureLines.push(line.slice(0, splitPos).trimEnd());
        structureLines.push("stream");
        flushStructure();
        inStream = true;
        streamLines = [];
        continue;
      }
      structureLines.push(line);
    } else if (trimmed === "endstream") {
      segments.push({ kind: "stream", text: streamLines.join("\n") });
      streamLines = [];
      inStream = false;
      structureLines.push(line);
    } else {
      streamLines.push(line);
    }
  }

  if (inStream) {
    segments.push({ kind: "stream", text: streamLines.join("\n") });
  } else {
    flushStructure();
  }
  return segments;
}

function readEscapedParenString(src: string, start: number): number {
  let depth = 1;
  let i = start + 1;
  while (i < src.length && depth > 0) {
    const ch = src.charCodeAt(i);
    if (ch === 0x5c) {
      if (src.charCodeAt(i + 1) === 0x5c) {
        // Escaped original PDF backslash "\\"
        if (src.charCodeAt(i + 2) === 0x5c && src.charCodeAt(i + 3) === 0x5c) {
          i += 4;
        } else if (src.charCodeAt(i + 2) === 0x5c && src.charCodeAt(i + 3) === 0x78) {
          i += 6;
        } else {
          i += 3;
        }
        continue;
      }
      if (src.charCodeAt(i + 1) === 0x78) {
        // Non-printable byte escape "\xNN"
        i += 4;
        continue;
      }
      i += 2;
      continue;
    }
    if (ch === 0x28) depth += 1;
    else if (ch === 0x29) depth -= 1;
    i += 1;
  }
  return i;
}

function readHexString(src: string, start: number): number {
  let i = start + 1;
  while (i < src.length && src.charCodeAt(i) !== 0x3e) {
    i += 1;
  }
  return Math.min(src.length, i + 1);
}

interface StructToken {
  kind: "dictOpen" | "dictClose" | "arrayOpen" | "arrayClose" | "comment" | "word";
  text: string;
}

function tokenizeStructure(src: string): StructToken[] {
  const tokens: StructToken[] = [];
  let i = 0;

  while (i < src.length) {
    const ch = src.charCodeAt(i);
    if (isWhitespaceChar(ch)) {
      i += 1;
      continue;
    }

    if (ch === 0x25) {
      let end = i + 1;
      while (end < src.length && src.charCodeAt(end) !== 0x0a) {
        end += 1;
      }
      tokens.push({ kind: "comment", text: src.slice(i, end) });
      i = end;
      continue;
    }

    if (ch === 0x3c && src.charCodeAt(i + 1) === 0x3c) {
      tokens.push({ kind: "dictOpen", text: "<<" });
      i += 2;
      continue;
    }

    if (ch === 0x3e && src.charCodeAt(i + 1) === 0x3e) {
      tokens.push({ kind: "dictClose", text: ">>" });
      i += 2;
      continue;
    }

    if (ch === 0x5b) {
      tokens.push({ kind: "arrayOpen", text: "[" });
      i += 1;
      continue;
    }

    if (ch === 0x5d) {
      tokens.push({ kind: "arrayClose", text: "]" });
      i += 1;
      continue;
    }

    if (ch === 0x28) {
      const end = readEscapedParenString(src, i);
      tokens.push({ kind: "word", text: src.slice(i, end) });
      i = end;
      continue;
    }

    if (ch === 0x3c) {
      const end = readHexString(src, i);
      tokens.push({ kind: "word", text: src.slice(i, end) });
      i = end;
      continue;
    }

    if (ch === 0x2f) {
      let end = i + 1;
      while (
        end < src.length &&
        !isWhitespaceChar(src.charCodeAt(end)) &&
        !isDelimiterChar(src.charCodeAt(end))
      ) {
        end += 1;
      }
      tokens.push({ kind: "word", text: src.slice(i, end) });
      i = end;
      continue;
    }

    let end = i;
    while (
      end < src.length &&
      !isWhitespaceChar(src.charCodeAt(end)) &&
      !isDelimiterChar(src.charCodeAt(end))
    ) {
      end += 1;
    }
    if (end === i) {
      tokens.push({ kind: "word", text: src[i]! });
      i += 1;
      continue;
    }
    tokens.push({ kind: "word", text: src.slice(i, end) });
    i = end;
  }

  return tokens;
}

type PdfNode =
  | { kind: "atom"; text: string }
  | { kind: "comment"; text: string }
  | { kind: "dict"; entries: Array<{ key: string; value?: PdfNode }>; closed: boolean }
  | { kind: "array"; items: PdfNode[]; closed: boolean };

function isIntegerWord(token: StructToken | undefined): boolean {
  return token?.kind === "word" && /^\d+$/.test(token.text);
}

function parsePdfValue(tokens: StructToken[], cursor: { index: number }): PdfNode | null {
  const token = tokens[cursor.index];
  if (!token) return null;

  if (token.kind === "comment") {
    cursor.index += 1;
    return { kind: "comment", text: token.text };
  }

  if (token.kind === "dictOpen") {
    cursor.index += 1;
    const entries: Array<{ key: string; value?: PdfNode }> = [];
    let closed = false;
    while (cursor.index < tokens.length) {
      const next = tokens[cursor.index]!;
      if (next.kind === "dictClose") {
        cursor.index += 1;
        closed = true;
        break;
      }
      if (next.kind === "comment") {
        cursor.index += 1;
        entries.push({ key: next.text });
        continue;
      }
      if (next.kind === "word" && next.text.startsWith("/")) {
        cursor.index += 1;
        while (tokens[cursor.index]?.kind === "comment") {
          cursor.index += 1;
        }
        const peek = tokens[cursor.index];
        if (!peek || peek.kind === "dictClose") {
          entries.push({ key: next.text });
          continue;
        }
        const value = parsePdfValue(tokens, cursor);
        entries.push(value ? { key: next.text, value } : { key: next.text });
        continue;
      }
      // Fallback for unexpected tokens inside a dict
      const fallback = parsePdfValue(tokens, cursor);
      if (fallback) {
        entries.push({
          key: fallback.kind === "atom" || fallback.kind === "comment" ? fallback.text : "",
          value: fallback.kind === "atom" || fallback.kind === "comment" ? undefined : fallback,
        });
      }
    }
    return { kind: "dict", entries, closed };
  }

  if (token.kind === "arrayOpen") {
    cursor.index += 1;
    const items: PdfNode[] = [];
    let closed = false;
    while (cursor.index < tokens.length) {
      const next = tokens[cursor.index]!;
      if (next.kind === "arrayClose") {
        cursor.index += 1;
        closed = true;
        break;
      }
      const item = parsePdfValue(tokens, cursor);
      if (item) items.push(item);
    }
    return { kind: "array", items, closed };
  }

  if (
    isIntegerWord(token) &&
    isIntegerWord(tokens[cursor.index + 1]) &&
    tokens[cursor.index + 2]?.kind === "word" &&
    tokens[cursor.index + 2]?.text === "R"
  ) {
    const refText = `${token.text} ${tokens[cursor.index + 1]!.text} R`;
    cursor.index += 3;
    return { kind: "atom", text: refText };
  }

  cursor.index += 1;
  return { kind: "atom", text: token.text };
}

function renderInlineNode(node: PdfNode): string | null {
  if (node.kind === "atom") return node.text;
  if (node.kind === "comment") return null;
  if (node.kind === "dict") {
    if (!node.closed || node.entries.length > 0) return null;
    return "<<>>";
  }
  if (!node.closed) return null;
  if (node.items.length === 0) return "[]";
  const rendered: string[] = [];
  let length = 2;
  for (const item of node.items) {
    const text = renderInlineNode(item);
    if (text === null) return null;
    rendered.push(text);
    length += text.length + 1;
    if (length > 100) return null;
  }
  return `[${rendered.join(" ")}]`;
}

function renderPdfNode(node: PdfNode, indent: number, annotated: boolean): string {
  const pad = "  ".repeat(indent);

  if (node.kind === "atom" || node.kind === "comment") {
    return node.text;
  }

  if (node.kind === "dict") {
    if (node.entries.length === 0) {
      return node.closed ? "<<>>" : "<<";
    }
    const lines = ["<<"];
    const innerPad = "  ".repeat(indent + 1);
    for (const entry of node.entries) {
      if (!entry.value) {
        const line = `${innerPad}${entry.key}`;
        lines.push(annotated ? annotateDictionaryLine(line) : line);
        continue;
      }
      if (!entry.key) {
        lines.push(`${innerPad}${renderPdfNode(entry.value, indent + 1, annotated)}`);
        continue;
      }
      const renderedValue = renderPdfNode(entry.value, indent + 1, annotated);
      const newlineIdx = renderedValue.indexOf("\n");
      if (newlineIdx === -1) {
        const line = `${innerPad}${entry.key} ${renderedValue}`;
        lines.push(annotated ? annotateDictionaryLine(line) : line);
      } else {
        const firstLine = `${innerPad}${entry.key} ${renderedValue.slice(0, newlineIdx)}`;
        lines.push(annotated ? annotateDictionaryLine(firstLine) : firstLine);
        lines.push(renderedValue.slice(newlineIdx + 1));
      }
    }
    if (node.closed) {
      lines.push(`${pad}>>`);
    }
    return lines.join("\n");
  }

  const inline = renderInlineNode(node);
  if (inline !== null) return inline;

  if (node.items.length === 0) {
    return node.closed ? "[]" : "[";
  }
  const lines = ["["];
  const innerPad = "  ".repeat(indent + 1);
  for (const item of node.items) {
    lines.push(`${innerPad}${renderPdfNode(item, indent + 1, annotated)}`);
  }
  if (node.closed) {
    lines.push(`${pad}]`);
  }
  return lines.join("\n");
}

function formatXrefLines(rawBlock: string, annotated: boolean): string[] {
  const lines = rawBlock.split("\n");
  const out: string[] = [];
  for (let i = 0; i < lines.length; i++) {
    const trimmed = lines[i]!.trim();
    if (!trimmed) continue;
    if (annotated) {
      const hint = findStructureComment(trimmed);
      if (hint) out.push(`% ${hint}`);
    }
    out.push(trimmed);
  }
  return out;
}

function formatStructureSegment(src: string, annotated: boolean): string {
  const linesOut: string[] = [];
  const pushBlank = () => {
    if (linesOut.length > 0 && linesOut[linesOut.length - 1] !== "") {
      linesOut.push("");
    }
  };
  const pushWithStructureHint = (line: string) => {
    if (annotated) {
      const hint = findStructureComment(line.trim());
      if (hint) linesOut.push(`% ${hint}`);
    }
    linesOut.push(line);
  };

  // Preserve raw xref table lines if an xref section appears without rewriting subsections.
  const rawLines = src.split("\n");
  let iLine = 0;
  let normalBuffer: string[] = [];

  const flushNormalBuffer = () => {
    if (normalBuffer.length === 0) return;
    const chunk = normalBuffer.join("\n");
    normalBuffer = [];
    const tokens = tokenizeStructure(chunk);
    const cursor = { index: 0 };

    while (cursor.index < tokens.length) {
      const tok = tokens[cursor.index]!;
      if (tok.kind === "comment") {
        cursor.index += 1;
        pushWithStructureHint(tok.text);
        continue;
      }

      if (
        isIntegerWord(tok) &&
        isIntegerWord(tokens[cursor.index + 1]) &&
        tokens[cursor.index + 2]?.kind === "word" &&
        tokens[cursor.index + 2]?.text === "obj"
      ) {
        const header = `${tok.text} ${tokens[cursor.index + 1]!.text} obj`;
        cursor.index += 3;
        pushBlank();
        pushWithStructureHint(header);
        continue;
      }

      if (
        tok.kind === "word" &&
        (tok.text === "endobj" ||
          tok.text === "stream" ||
          tok.text === "endstream" ||
          tok.text === "trailer" ||
          tok.text === "%%EOF")
      ) {
        cursor.index += 1;
        if (tok.text === "trailer") pushBlank();
        pushWithStructureHint(tok.text);
        if (tok.text === "endobj" || tok.text === "%%EOF") pushBlank();
        continue;
      }

      if (tok.kind === "word" && tok.text === "startxref") {
        cursor.index += 1;
        pushBlank();
        pushWithStructureHint("startxref");
        if (tokens[cursor.index]?.kind === "word") {
          linesOut.push(tokens[cursor.index]!.text);
          cursor.index += 1;
        }
        continue;
      }

      const node = parsePdfValue(tokens, cursor);
      if (node) {
        const rendered = renderPdfNode(node, 0, annotated);
        for (const renderedLine of rendered.split("\n")) {
          linesOut.push(renderedLine);
        }
      }
    }
  };

  while (iLine < rawLines.length) {
    const line = rawLines[iLine]!;
    const trimmed = line.trim();
    if (trimmed === "xref") {
      flushNormalBuffer();
      pushBlank();
      const xrefBlock: string[] = [trimmed];
      iLine += 1;
      while (iLine < rawLines.length) {
        const nextTrimmed = rawLines[iLine]!.trim();
        if (
          nextTrimmed === "trailer" ||
          nextTrimmed.startsWith("trailer ") ||
          nextTrimmed.startsWith("trailer<<") ||
          nextTrimmed === "startxref" ||
          nextTrimmed === "%%EOF" ||
          /^\d+[ \t]+\d+[ \t]+obj\b/.test(nextTrimmed)
        ) {
          break;
        }
        xrefBlock.push(rawLines[iLine]!);
        iLine += 1;
      }
      linesOut.push(...formatXrefLines(xrefBlock.join("\n"), annotated));
      continue;
    }
    normalBuffer.push(line);
    iLine += 1;
  }
  flushNormalBuffer();

  while (linesOut.length > 0 && linesOut[linesOut.length - 1] === "") {
    linesOut.pop();
  }
  return linesOut.join("\n");
}

function formatStructuredBytes(
  bytes: Uint8Array,
  start: number,
  end: number,
  annotated: boolean,
): string {
  const normalized = escapeBytesNormalized(bytes, start, end);
  const segments = splitStructureAndStreams(normalized);
  const parts: string[] = [];

  if (annotated) {
    parts.push(`% 文件字节偏移 [${start}, ${end})`);
  }

  for (const segment of segments) {
    if (segment.kind === "structure") {
      const formatted = formatStructureSegment(segment.text, annotated);
      if (formatted) parts.push(formatted);
    } else if (segment.text.length > 0) {
      if (looksLikePlainContentStream(segment.text)) {
        parts.push(formatContentStreamBody(segment.text, { formatted: true, annotated }));
      } else {
        parts.push(segment.text);
      }
    }
  }

  return parts.join("\n");
}

export function formatRevisionStream(
  bytes: Uint8Array,
  start: number,
  end: number,
  options: RevisionStreamFormatOptions,
): string {
  let text: string;
  if (options.formatted) {
    text = formatStructuredBytes(bytes, start, end, options.annotated);
  } else if (options.annotated) {
    text = formatAnnotatedRawBytes(bytes, start, end);
  } else {
    text = escapeBytes(bytes, start, end);
  }

  if (options.escapeBinary !== false) return text;
  // Parse escapes after formatting so binary bytes cannot affect PDF syntax detection.
  return text.replace(/\\(?:\\|x([0-9A-F]{2}))/g, (_match, hex: string | undefined) =>
    hex === undefined ? "\\" : String.fromCharCode(Number.parseInt(hex, 16)),
  );
}
