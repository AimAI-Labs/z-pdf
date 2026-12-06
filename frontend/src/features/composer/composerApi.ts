import { triggerPdfDownload } from "@/lib/download";
import { fetchWithDefaults, readPdfResponseHeaders, RequestError } from "@/lib/http";
import type { ComposeExportRequest, ParseMode, ParsedPdfTemplate } from "./types";

export { triggerPdfDownload };

const ERROR_MESSAGES: Record<string, string> = {
  BAD_REQUEST: "请求参数或 PDF 模板格式不正确，请检查后重试。",
  PDF_TOO_LARGE: "PDF 文件超过 25 MiB 上限。",
  PDF_ENCRYPTED: "暂不支持加密 PDF 模板。",
  PDF_INVALID: "PDF 已损坏或包含不支持的结构。",
  PAGE_LIMIT: "PDF 页数超过处理上限。",
  TRANSFER_BUSY: "PDF 服务繁忙，请稍后重试。",
  REQUEST_TOO_LARGE: "请求数据过大，请适当精简后重试。",
  PROCESSING_BUSY: "PDF 处理繁忙，请稍后重试。",
  PROCESSING_TIMEOUT: "PDF 解析超时。",
  DEPENDENCY_UNAVAILABLE: "服务暂不可用，请稍后重试。",
};

function formatRequestError(error: unknown, fallback: string): Error {
  if (error instanceof RequestError) {
    const msg =
      (error.problem.code && ERROR_MESSAGES[error.problem.code]) ||
      error.problem.detail ||
      `${fallback}（HTTP ${error.status}）。`;
    return new Error(error.problem.traceId ? `${msg}（追踪号 ${error.problem.traceId}）` : msg);
  }
  return error instanceof Error ? error : new Error(fallback);
}

/**
 * 调用后端独立无状态接口解析 PDF（支持 AcroForm、XFA 表单与纯图形/表格版面）。
 */
export async function parsePdfTemplateOnServer(
  bytes: Uint8Array,
  filename: string,
  mode: ParseMode = "AUTO",
): Promise<ParsedPdfTemplate> {
  const form = new FormData();
  form.append("file", new Blob([bytes as BlobPart], { type: "application/pdf" }), filename);
  form.append("mode", mode);

  try {
    const response = await fetchWithDefaults("/api/v1/composer/parse", {
      method: "POST",
      body: form,
    });
    return (await response.json()) as ParsedPdfTemplate;
  } catch (error) {
    throw formatRequestError(error, "解析 PDF 模板失败");
  }
}

export async function exportComposedPdf(payload: ComposeExportRequest): Promise<{
  bytes: Uint8Array;
  filename: string;
  pageCount: number;
  sha256: string;
}> {
  try {
    const response = await fetchWithDefaults("/api/v1/composer/export", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Accept: "application/pdf, application/problem+json",
      },
      body: JSON.stringify(payload),
    });
    const base = await readPdfResponseHeaders(response, payload.filename || "composed-form.pdf");
    return {
      bytes: base.bytes,
      filename: base.filename,
      pageCount: base.pageCount || payload.pages.length,
      sha256: base.sha256,
    };
  } catch (error) {
    throw formatRequestError(error, "导出 PDF 失败");
  }
}
