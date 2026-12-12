export type PdfFilterName = "FlateDecode" | "ASCIIHexDecode" | "ASCII85Decode" | "RunLengthDecode";

export interface FilterCatalogItem {
  id: PdfFilterName;
  label: string;
  summary: string;
  typicalUse: string;
}

export const FILTER_CATALOG: readonly FilterCatalogItem[] = [
  {
    id: "FlateDecode",
    label: "FlateDecode (zlib / Deflate)",
    summary: "PDF 1.2+ 最核心的无损压缩过滤器，底层使用 zlib + deflate 算法。",
    typicalUse: "内容流、交叉引用流、嵌入字体与无损像素流压缩",
  },
  {
    id: "ASCIIHexDecode",
    label: "ASCIIHexDecode (十六进制)",
    summary: "将每个字节拆成两位 0-9A-F 字符并以 '>' 结尾，体积翻倍但纯 ASCII 可读。",
    typicalUse: "教学演示、纯文本协议调试与早年 7-bit 传输通道",
  },
  {
    id: "ASCII85Decode",
    label: "ASCII85Decode (Base85)",
    summary:
      "每 4 字节编码为 5 个可打印 ASCII 字符，全零块简写为 'z'，以 '~>' 结尾，比 Base64 更紧凑。",
    typicalUse: "PostScript / PDF 中安全嵌入二进制图片或加密流",
  },
  {
    id: "RunLengthDecode",
    label: "RunLengthDecode (RLE 行程编码)",
    summary: "PackBits 规则压缩连续重复字节（128..255 表示重复），末尾以 0x80 (128) 结束。",
    typicalUse: "大面积纯白/单色扫描二值图或简单掩码",
  },
];

export interface PipelineStageResult {
  filter: PdfFilterName;
  inputBytes: number;
  outputBytes: number;
  ratioPercent: number;
  hexPreview: string;
  asciiPreview: string;
  unsupported?: boolean;
  note: string;
}

export interface FilterPipelineResult {
  rawBytes: number;
  finalBytes: number;
  totalRatioPercent: number;
  stages: PipelineStageResult[];
  decodeOrderFilters: PdfFilterName[];
  pdfStreamSnippet: string;
  unsupportedMessage?: string;
}

const textEncoder = new TextEncoder();

function toArrayBufferView(bytes: Uint8Array): Uint8Array<ArrayBuffer> {
  const buf = new ArrayBuffer(bytes.byteLength);
  const out = new Uint8Array(buf);
  out.set(bytes);
  return out;
}

export function formatHexPreview(bytes: Uint8Array, maxBytes = 64): string {
  const limit = Math.min(bytes.byteLength, maxBytes);
  const parts: string[] = [];
  for (let i = 0; i < limit; i += 1) {
    parts.push(bytes[i]!.toString(16).toUpperCase().padStart(2, "0"));
  }
  return bytes.byteLength > maxBytes ? `${parts.join(" ")} ...` : parts.join(" ");
}

export function formatAsciiPreview(bytes: Uint8Array, maxChars = 160): string {
  let out = "";
  const limit = Math.min(bytes.byteLength, maxChars);
  for (let i = 0; i < limit; i += 1) {
    const b = bytes[i]!;
    if (b === 0x0a) out += "\\n";
    else if (b === 0x0d) out += "\\r";
    else if (b >= 0x20 && b <= 0x7e) out += String.fromCharCode(b);
    else out += ".";
  }
  return bytes.byteLength > maxChars ? `${out}...` : out;
}

export function encodeAsciiHex(input: Uint8Array): Uint8Array<ArrayBuffer> {
  const hexChars = "0123456789ABCDEF";
  const out = new Uint8Array(new ArrayBuffer(input.byteLength * 2 + 1));
  for (let i = 0; i < input.byteLength; i += 1) {
    const b = input[i]!;
    out[i * 2] = hexChars.charCodeAt((b >> 4) & 0x0f);
    out[i * 2 + 1] = hexChars.charCodeAt(b & 0x0f);
  }
  out[out.byteLength - 1] = 0x3e; // '>' EOD
  return out;
}

export function encodeAscii85(input: Uint8Array): Uint8Array<ArrayBuffer> {
  const chars: string[] = [];
  for (let i = 0; i < input.byteLength; i += 4) {
    const remain = Math.min(4, input.byteLength - i);
    let val = 0;
    for (let k = 0; k < 4; k += 1) {
      val = val * 256 + (k < remain ? input[i + k]! : 0);
    }
    if (remain === 4 && val === 0) {
      chars.push("z");
      continue;
    }
    const digits = [0, 0, 0, 0, 0];
    let tmp = val >>> 0;
    for (let d = 4; d >= 0; d -= 1) {
      digits[d] = tmp % 85;
      tmp = Math.floor(tmp / 85);
    }
    const emitCount = remain + 1;
    for (let d = 0; d < emitCount; d += 1) {
      chars.push(String.fromCharCode(digits[d]! + 33));
    }
  }
  chars.push("~>");
  return toArrayBufferView(textEncoder.encode(chars.join("")));
}

export function encodeRunLength(input: Uint8Array): Uint8Array<ArrayBuffer> {
  const out: number[] = [];
  let i = 0;
  while (i < input.byteLength) {
    let runLen = 1;
    while (i + runLen < input.byteLength && input[i + runLen] === input[i] && runLen < 128) {
      runLen += 1;
    }
    if (runLen >= 2) {
      out.push(257 - runLen, input[i]!);
      i += runLen;
    } else {
      const literalStart = i;
      let litLen = 0;
      while (i < input.byteLength && litLen < 128) {
        const nextSame = i + 1 < input.byteLength && input[i] === input[i + 1];
        if (nextSame && litLen > 0) break;
        litLen += 1;
        i += 1;
        if (nextSame) break;
      }
      out.push(litLen - 1);
      for (let k = 0; k < litLen; k += 1) {
        out.push(input[literalStart + k]!);
      }
    }
  }
  out.push(128); // EOD 0x80
  return toArrayBufferView(new Uint8Array(out));
}

async function encodeFlate(
  input: Uint8Array,
): Promise<{ bytes: Uint8Array<ArrayBuffer>; unsupported: boolean }> {
  if (typeof CompressionStream === "undefined") {
    return { bytes: toArrayBufferView(input), unsupported: true };
  }
  try {
    const cs = new CompressionStream("deflate");
    const writer = cs.writable.getWriter();
    await writer.write(toArrayBufferView(input));
    await writer.close();
    const buf = await new Response(cs.readable).arrayBuffer();
    return { bytes: new Uint8Array(buf), unsupported: false };
  } catch {
    return { bytes: toArrayBufferView(input), unsupported: true };
  }
}

export async function runFilterPipeline(
  plainText: string,
  encodeFilters: readonly PdfFilterName[],
): Promise<FilterPipelineResult> {
  let current: Uint8Array<ArrayBuffer> = toArrayBufferView(textEncoder.encode(plainText));
  const rawBytes = current.byteLength;
  const stages: PipelineStageResult[] = [];
  let unsupportedMessage: string | undefined;

  for (const filter of encodeFilters) {
    const inputBytes = current.byteLength;
    let nextBytes: Uint8Array<ArrayBuffer>;
    let unsupported = false;
    let note = "";

    if (filter === "FlateDecode") {
      const res = await encodeFlate(current);
      nextBytes = res.bytes;
      unsupported = res.unsupported;
      if (unsupported) {
        unsupportedMessage = "当前浏览器环境不支持 CompressionStream('deflate')，已原样透传字节。";
        note = "当前环境未暴露 zlib CompressionStream 接口，原样透传。";
      } else {
        note = "调用浏览器原生 zlib deflate 压缩，生成带 0x78 头与 Adler-32 校验的流字节。";
      }
    } else if (filter === "ASCIIHexDecode") {
      nextBytes = encodeAsciiHex(current);
      note = "每 1 字节扩展为 2 位十六进制文本，并附带结束符 '>'。";
    } else if (filter === "ASCII85Decode") {
      nextBytes = encodeAscii85(current);
      note = "每 4 字节映射为 5 个可打印 ASCII 字符，并以 '~>' 结束。";
    } else {
      nextBytes = encodeRunLength(current);
      note = "按连续重复段压缩（0..127 原样拷贝，129..255 重复填充，128 为 EOD）。";
    }

    const ratioPercent =
      inputBytes === 0 ? 100 : Math.round((nextBytes.byteLength / inputBytes) * 100);
    stages.push({
      filter,
      inputBytes,
      outputBytes: nextBytes.byteLength,
      ratioPercent,
      hexPreview: formatHexPreview(nextBytes, 40),
      asciiPreview: formatAsciiPreview(nextBytes, 140),
      unsupported,
      note,
    });
    current = nextBytes;
  }

  // PDF 规范：/Filter 数组中列出的顺序是解码顺序，因此是编码顺序的逆序
  const decodeOrderFilters = [...encodeFilters].reverse();
  const filterDictPart =
    decodeOrderFilters.length === 0
      ? ""
      : decodeOrderFilters.length === 1
        ? ` /Filter /${decodeOrderFilters[0]}`
        : ` /Filter [${decodeOrderFilters.map((f) => `/${f}`).join(" ")}]`;

  const bodyPreview =
    current.byteLength === 0
      ? ""
      : encodeFilters.some((f) => f === "ASCIIHexDecode" || f === "ASCII85Decode")
        ? formatAsciiPreview(current, 240)
        : `<二进制编码载荷 ${current.byteLength} B · HEX 前缀: ${formatHexPreview(current, 20)}>`;

  const pdfStreamSnippet = [
    "4 0 obj",
    `<< /Length ${current.byteLength}${filterDictPart} >>`,
    "stream",
    bodyPreview,
    "endstream",
    "endobj",
  ].join("\n");

  const totalRatioPercent =
    rawBytes === 0 ? 100 : Math.round((current.byteLength / rawBytes) * 100);

  return {
    rawBytes,
    finalBytes: current.byteLength,
    totalRatioPercent,
    stages,
    decodeOrderFilters,
    pdfStreamSnippet,
    unsupportedMessage,
  };
}

// 轻量纯 JS SHA-256（用于 HTTP 等非安全上下文缺少 crypto.subtle 时的透明回退）
const SHA256_K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
]);

function rotr(val: number, bits: number): number {
  return (val >>> bits) | (val << (32 - bits));
}

function sha256FallbackHex(data: Uint8Array): string {
  const h = new Uint32Array([
    0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
  ]);
  const bitLen = data.byteLength * 8;
  const paddedLen = Math.ceil((data.byteLength + 9) / 64) * 64;
  const padded = new Uint8Array(paddedLen);
  padded.set(data);
  padded[data.byteLength] = 0x80;
  const view = new DataView(padded.buffer);
  view.setUint32(paddedLen - 8, Math.floor(bitLen / 0x100000000), false);
  view.setUint32(paddedLen - 4, bitLen >>> 0, false);

  const w = new Uint32Array(64);
  for (let offset = 0; offset < paddedLen; offset += 64) {
    for (let i = 0; i < 16; i += 1) {
      w[i] = view.getUint32(offset + i * 4, false);
    }
    for (let i = 16; i < 64; i += 1) {
      const s0 = rotr(w[i - 15]!, 7) ^ rotr(w[i - 15]!, 18) ^ (w[i - 15]! >>> 3);
      const s1 = rotr(w[i - 2]!, 17) ^ rotr(w[i - 2]!, 19) ^ (w[i - 2]! >>> 10);
      w[i] = (w[i - 16]! + s0 + w[i - 7]! + s1) >>> 0;
    }

    let a = h[0]!;
    let b = h[1]!;
    let c = h[2]!;
    let d = h[3]!;
    let e = h[4]!;
    let f = h[5]!;
    let g = h[6]!;
    let hh = h[7]!;

    for (let i = 0; i < 64; i += 1) {
      const s1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
      const ch = (e & f) ^ (~e & g);
      const temp1 = (hh + s1 + ch + SHA256_K[i]! + w[i]!) >>> 0;
      const s0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
      const maj = (a & b) ^ (a & c) ^ (b & c);
      const temp2 = (s0 + maj) >>> 0;

      hh = g;
      g = f;
      f = e;
      e = (d + temp1) >>> 0;
      d = c;
      c = b;
      b = a;
      a = (temp1 + temp2) >>> 0;
    }

    h[0] = (h[0]! + a) >>> 0;
    h[1] = (h[1]! + b) >>> 0;
    h[2] = (h[2]! + c) >>> 0;
    h[3] = (h[3]! + d) >>> 0;
    h[4] = (h[4]! + e) >>> 0;
    h[5] = (h[5]! + f) >>> 0;
    h[6] = (h[6]! + g) >>> 0;
    h[7] = (h[7]! + hh) >>> 0;
  }

  return Array.from(h)
    .map((n) => n.toString(16).padStart(8, "0"))
    .join("");
}

export async function sha256Hex(bytes: Uint8Array): Promise<string> {
  if (typeof globalThis.crypto !== "undefined" && globalThis.crypto.subtle) {
    const buf = new ArrayBuffer(bytes.byteLength);
    new Uint8Array(buf).set(bytes);
    const digest = await globalThis.crypto.subtle.digest("SHA-256", buf);
    return Array.from(new Uint8Array(digest))
      .map((b) => b.toString(16).padStart(2, "0"))
      .join("");
  }
  return sha256FallbackHex(bytes);
}

export type ByteRangeDemoMode = "valid" | "tampered" | "incremental";

export interface ByteRangeDemoResult {
  mode: ByteRangeDemoMode;
  byteRange: readonly [number, number, number, number];
  range1Text: string;
  sigHoleText: string;
  range2Text: string;
  appendedText: string;
  range1Bytes: number;
  sigHoleBytes: number;
  range2Bytes: number;
  appendedBytes: number;
  totalBytes: number;
  expectedHash: string;
  actualHash: string;
  hashMatched: boolean;
  coversWholeFile: boolean;
  verdictTitle: string;
  verdictDetail: string;
}

export const DEFAULT_SIGNED_CLAUSE = "Amount: RMB 1,000.00";

export async function evaluateByteRangeDemo(
  mode: ByteRangeDemoMode,
  customClauseText?: string,
): Promise<ByteRangeDemoResult> {
  const buildRange1 = (clause: string) =>
    `%PDF-1.7\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n4 0 obj << /Length ${42 + clause.length} >>\nstream\nBT /F1 12 Tf 40 120 Td (${clause}) Tj ET\nendstream\nendobj\n8 0 obj << /Type /Sig /Filter /Adobe.PPKLite /ByteRange [0 ... ] /Contents `;

  const originalRange1 = buildRange1(DEFAULT_SIGNED_CLAUSE);
  const sigHoleText = "<308202A406092A864886F70D010702...00000000>";
  const range2Text =
    "\n>>\nendobj\nxref\n...\ntrailer << /Size 9 /Root 1 0 R >>\nstartxref\n612\n%%EOF\n";

  const activeClause =
    mode === "tampered"
      ? (customClauseText ?? "Amount: RMB 9,000.00")
      : mode === "valid" && customClauseText !== undefined
        ? customClauseText
        : DEFAULT_SIGNED_CLAUSE;

  const activeRange1 = buildRange1(activeClause);
  const appendedText =
    mode === "incremental"
      ? "\n% --- Rev 2: 签署后合法增量追加新批注/第二签 ---\n9 0 obj << /Type /Annot /Subtype /Text /Contents (Approved) >> endobj\nxref\n9 1\n0000000720 00000 n \ntrailer << /Size 10 /Prev 612 >>\nstartxref\n810\n%%EOF\n"
      : "";

  const origR1Bytes = textEncoder.encode(originalRange1);
  const r1Bytes = textEncoder.encode(activeRange1);
  const holeBytes = textEncoder.encode(sigHoleText);
  const r2Bytes = textEncoder.encode(range2Text);
  const appBytes = textEncoder.encode(appendedText);

  // 用原始签署文本计算签署瞬间封装在 CMS 里的基准摘要
  const expectedConcat = new Uint8Array(origR1Bytes.byteLength + r2Bytes.byteLength);
  expectedConcat.set(origR1Bytes, 0);
  expectedConcat.set(r2Bytes, origR1Bytes.byteLength);
  const expectedHash = await sha256Hex(expectedConcat);

  // 用当前 Range1 + Range2 计算实际验签摘要
  const actualConcat = new Uint8Array(r1Bytes.byteLength + r2Bytes.byteLength);
  actualConcat.set(r1Bytes, 0);
  actualConcat.set(r2Bytes, r1Bytes.byteLength);
  const actualHash = await sha256Hex(actualConcat);

  const range1Len = r1Bytes.byteLength;
  const sigHoleLen = holeBytes.byteLength;
  const range2Offset = range1Len + sigHoleLen;
  const range2Len = r2Bytes.byteLength;
  const totalBytes = range2Offset + range2Len + appBytes.byteLength;

  const hashMatched = expectedHash === actualHash;
  const coversWholeFile = range2Offset + range2Len === totalBytes;

  let verdictTitle = "";
  let verdictDetail = "";

  if (!hashMatched) {
    verdictTitle = "验签失败：文档已被篡改（SHA-256 不匹配）";
    verdictDetail =
      "Range 1 中正文字节发生了变化，导致实时计算的 SHA-256 与签名时封存的摘要不一致，签名立即失效。";
  } else if (!coversWholeFile) {
    verdictTitle = "第一签哈希通过，但未覆盖文件末尾（存在后续增量修订）";
    verdictDetail =
      "Range 1 + Range 2 字节未受损，因此第一签数学校验仍通过；但末尾多出合法的 Rev 2 字节，须进一步按增量修订检查（如第二签或批注权限）。";
  } else {
    verdictTitle = "验签通过：完整覆盖整份文档且字节零篡改";
    verdictDetail =
      "ByteRange 恰好跳过了 /Contents <...> 自身占位符，两侧字节拼接的 SHA-256 与签名摘要完全一致，且覆盖至最后一个 %%EOF。";
  }

  return {
    mode,
    byteRange: [0, range1Len, range2Offset, range2Len],
    range1Text: activeRange1,
    sigHoleText,
    range2Text,
    appendedText,
    range1Bytes: range1Len,
    sigHoleBytes: sigHoleLen,
    range2Bytes: range2Len,
    appendedBytes: appBytes.byteLength,
    totalBytes,
    expectedHash,
    actualHash,
    hashMatched,
    coversWholeFile,
    verdictTitle,
    verdictDetail,
  };
}
