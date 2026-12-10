const BYTE_TEXT = Array.from({ length: 256 }, (_, byte) => {
  if (byte === 0x5c) return "\\\\";
  if (byte === 9 || byte === 10 || (byte >= 32 && byte <= 126)) return String.fromCharCode(byte);
  return `\\x${byte.toString(16).padStart(2, "0").toUpperCase()}`;
});

const STRUCTURE_COMMENTS: [RegExp, string][] = [
  [/^%PDF-\d+\.\d+$/, "PDF 文件头及声明版本"],
  [/^\d+[ \t]+\d+[ \t]+obj\b/, "间接对象开始，前两个数字是对象号与生成号"],
  [/^endobj$/, "间接对象结束"],
  [/^stream$/, "原始流数据开始，编码方式见对象字典中的 /Filter"],
  [/^endstream$/, "原始流数据结束"],
  [/^xref$/, "交叉引用表，记录对象的文件位置"],
  [/^trailer\b/, "文件尾字典，提供根对象与上一版交叉引用等入口"],
  [/^startxref$/, "下一行是本次修订的交叉引用字节偏移"],
  [/^%%EOF$/, "当前 PDF 修订结束"],
];

function escapeBytes(bytes: Uint8Array, start: number, end: number): string {
  let text = "";
  for (const byte of bytes.subarray(start, end)) text += BYTE_TEXT[byte];
  return text;
}

export function formatRevisionStream(
  bytes: Uint8Array,
  start: number,
  end: number,
  annotated: boolean,
): string {
  if (!annotated) return escapeBytes(bytes, start, end);

  const output = [`% 文件字节偏移 [${start}, ${end})\n`];
  let lineStart = start;
  let startsOnLineBoundary =
    start === 0 || bytes[start - 1] === 10 || (bytes[start - 1] === 13 && bytes[start] !== 10);

  function appendLine(lineEnd: number, endsOnLineBoundary: boolean) {
    const line = escapeBytes(bytes, lineStart, lineEnd);
    if (startsOnLineBoundary && endsOnLineBoundary) {
      const token = line.replace(/(?:\\x0D)?\n?$/, "").trim();
      const hint = STRUCTURE_COMMENTS.find(([pattern]) => pattern.test(token))?.[1];
      if (hint) output.push(`% ${hint}\n`);
    }
    output.push(line);
    lineStart = lineEnd;
    startsOnLineBoundary = true;
  }

  for (let offset = start; offset < end; offset++) {
    if (bytes[offset] === 10) {
      appendLine(offset + 1, true);
    } else if (bytes[offset] === 13 && bytes[offset + 1] !== 10) {
      appendLine(offset + 1, true);
      output.push("\n");
    }
  }
  if (lineStart < end) {
    appendLine(end, end === bytes.length || bytes[end] === 10 || bytes[end] === 13);
  }
  return output.join("");
}
