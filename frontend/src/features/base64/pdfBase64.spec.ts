import { describe, expect, it } from "vite-plus/test";
import { decodePdf, encodePdf, maxPdfBytes, pdfDataUrlPrefix } from "./pdfBase64";

const samplePdfBytes = new TextEncoder().encode("%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF\n");

describe("pdfBase64", () => {
  it("支持纯 Base64 与 Data URL 往返编解码", () => {
    const raw = encodePdf(samplePdfBytes, false);
    expect(raw.startsWith(pdfDataUrlPrefix)).toBe(false);
    expect(Array.from(decodePdf(raw))).toEqual(Array.from(samplePdfBytes));

    const dataUrl = encodePdf(samplePdfBytes, true);
    expect(dataUrl.startsWith(pdfDataUrlPrefix)).toBe(true);
    expect(Array.from(decodePdf(`  ${dataUrl}\n`))).toEqual(Array.from(samplePdfBytes));
  });

  it("拒绝非 PDF 文件头或非法 Base64 输入", () => {
    const plainBytes = new TextEncoder().encode("not a pdf");
    expect(() => encodePdf(plainBytes, false)).toThrow("未找到 PDF 文件头。");

    const plainBase64 = btoa("hello world");
    expect(() => decodePdf(plainBase64)).toThrow("未找到 PDF 文件头。");
    expect(() => decodePdf("   ")).toThrow("请输入 Base64 文本。");
    expect(() => decodePdf("data:text/plain;base64,SGVsbG8=")).toThrow(
      "请输入以 data:application/pdf;base64, 开头的 PDF Data URL。",
    );
    expect(() => decodePdf("abc")).toThrow("Base64 长度或填充错误。");
    expect(() => decodePdf("ab$=")).toThrow("Base64 包含非法字符或错误的填充。");
  });

  it("限制解码后文件大小不超过 8 MiB", () => {
    const oversizedBase64 = "AAAA".repeat(Math.ceil((maxPdfBytes + 3) / 3));
    expect(() => decodePdf(oversizedBase64)).toThrow("解码后的文件超过 8 MiB。");
  });
});
