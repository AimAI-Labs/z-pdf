import type { ComposeExportRequest, ParseMode, ParsedPdfTemplate } from "./types";

interface ApiProblemPayload {
  code?: string;
  detail?: string;
  traceId?: string;
}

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

function parseFilename(disposition: string | null, fallback: string): string {
  if (!disposition) return fallback;
  const utf8Match = /filename\*=UTF-8''([^;]+)/i.exec(disposition);
  if (utf8Match?.[1]) {
    try {
      return decodeURIComponent(utf8Match[1]);
    } catch {
      return fallback;
    }
  }
  const basicMatch = /filename="([^"]+)"/i.exec(disposition);
  return basicMatch?.[1] || fallback;
}

function buildProblemError(problem: ApiProblemPayload, status: number, fallback: string): Error {
  const msg =
    (problem.code && ERROR_MESSAGES[problem.code]) ||
    problem.detail ||
    `${fallback}（HTTP ${status}）。`;
  return new Error(problem.traceId ? `${msg}（追踪号 ${problem.traceId}）` : msg);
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

  const response = await fetch("/api/v1/composer/parse", {
    method: "POST",
    headers: {
      Accept: "application/json, application/problem+json",
      "X-Requested-With": "XMLHttpRequest",
    },
    credentials: "same-origin",
    cache: "no-store",
    body: form,
  });

  if (!response.ok) {
    const problem = (await response.json().catch(() => ({}))) as ApiProblemPayload;
    throw buildProblemError(problem, response.status, "解析 PDF 模板失败");
  }

  return (await response.json()) as ParsedPdfTemplate;
}

export async function exportComposedPdf(payload: ComposeExportRequest): Promise<{
  bytes: Uint8Array;
  filename: string;
  pageCount: number;
  sha256: string;
}> {
  const response = await fetch("/api/v1/composer/export", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Accept: "application/pdf, application/problem+json",
      "X-Requested-With": "XMLHttpRequest",
    },
    credentials: "same-origin",
    cache: "no-store",
    body: JSON.stringify(payload),
  });

  if (!response.ok) {
    const problem = (await response.json().catch(() => ({}))) as ApiProblemPayload;
    throw buildProblemError(problem, response.status, "导出 PDF 失败");
  }

  const buffer = await response.arrayBuffer();
  const pageCount = Number.parseInt(response.headers.get("X-Pdf-Page-Count") ?? "0", 10);
  return {
    bytes: new Uint8Array(buffer),
    filename: parseFilename(
      response.headers.get("Content-Disposition"),
      payload.filename || "composed-form.pdf",
    ),
    pageCount: Number.isFinite(pageCount) ? pageCount : payload.pages.length,
    sha256: response.headers.get("X-Pdf-Sha256") ?? "",
  };
}

export function triggerPdfDownload(bytes: Uint8Array, filename: string): void {
  const blob = new Blob([bytes as BlobPart], { type: "application/pdf" });
  const url = URL.createObjectURL(blob);
  const link = window.document.createElement("a");
  link.href = url;
  link.download = filename.toLowerCase().endsWith(".pdf") ? filename : `${filename}.pdf`;
  window.document.body.appendChild(link);
  link.click();
  link.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}
