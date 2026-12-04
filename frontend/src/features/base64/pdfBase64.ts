export const maxPdfBytes = 8 * 1024 * 1024;
export const pdfDataUrlPrefix = "data:application/pdf;base64,";
export const maxInputLength =
  Math.ceil(maxPdfBytes / 3) * 4 + pdfDataUrlPrefix.length + 1024 * 1024;

const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
const byteArray = Uint8Array as Uint8ArrayConstructor & {
  fromBase64?: (
    value: string,
    options: { lastChunkHandling: "strict" },
  ) => Uint8Array<ArrayBuffer>;
};

function requirePdfHeader(bytes: Uint8Array) {
  const header = new TextDecoder().decode(bytes.subarray(0, 1024));
  if (!header.includes("%PDF-")) {
    throw new Error("未找到 PDF 文件头。");
  }
}

export function encodePdf(bytes: Uint8Array, dataUrl: boolean): string {
  requirePdfHeader(bytes);
  const nativeBytes = bytes as Uint8Array & { toBase64?: () => string };
  const base64 = nativeBytes.toBase64 ? nativeBytes.toBase64() : encodeWithBtoa(bytes);
  return dataUrl ? pdfDataUrlPrefix + base64 : base64;
}

function encodeWithBtoa(bytes: Uint8Array): string {
  const chunks: string[] = [];
  const chunkSize = 24 * 1024;
  // Full chunks end on a three-byte boundary, so only the final chunk can need padding.
  for (let start = 0; start < bytes.length; start += chunkSize) {
    chunks.push(btoa(String.fromCharCode(...bytes.subarray(start, start + chunkSize))));
  }
  return chunks.join("");
}

export function decodePdf(source: string): Uint8Array<ArrayBuffer> {
  if (source.length > maxInputLength) {
    throw new Error("Base64 文本超过输入上限。");
  }
  let value = source.replace(/^[\t\n\f\r ]+/, "");
  if (value.slice(0, 5).toLowerCase() === "data:") {
    if (value.slice(0, pdfDataUrlPrefix.length).toLowerCase() !== pdfDataUrlPrefix) {
      throw new Error("请输入以 data:application/pdf;base64, 开头的 PDF Data URL。");
    }
    value = value.slice(pdfDataUrlPrefix.length);
  }
  value = value.replace(/[\t\n\f\r ]+/g, "");
  if (!value) {
    throw new Error("请输入 Base64 文本。");
  }

  const padding = value.endsWith("==") ? 2 : value.endsWith("=") ? 1 : 0;
  if (value.length % 4 !== 0) {
    throw new Error("Base64 长度或填充错误。");
  }
  if ((value.length / 4) * 3 - padding > maxPdfBytes) {
    throw new Error("解码后的文件超过 8 MiB。");
  }
  const digits = padding ? value.slice(0, -padding) : value;
  if (/[^A-Za-z0-9+/]/.test(digits)) {
    throw new Error("Base64 包含非法字符或错误的填充。");
  }
  const lastDigit = alphabet.indexOf(digits.charAt(digits.length - 1));
  if (padding && lastDigit % (padding === 2 ? 16 : 4) !== 0) {
    throw new Error("Base64 末尾的填充位无效。");
  }

  const bytes = byteArray.fromBase64
    ? byteArray.fromBase64(value, { lastChunkHandling: "strict" })
    : decodeWithAtob(value);
  requirePdfHeader(bytes);
  return bytes;
}

function decodeWithAtob(value: string): Uint8Array<ArrayBuffer> {
  const binary = atob(value);
  const bytes = new Uint8Array(binary.length);
  for (let index = 0; index < bytes.length; index++) {
    bytes[index] = binary.charCodeAt(index);
  }
  return bytes;
}
