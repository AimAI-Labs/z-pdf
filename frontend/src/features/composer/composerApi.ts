import type { ComposeExportRequest } from "./types";

interface ApiProblemPayload {
  code?: string;
  detail?: string;
  traceId?: string;
}

const ERROR_MESSAGES: Record<string, string> = {
  BAD_REQUEST: "拼装页面或控件参数不合法，请检查后重试。",
  TRANSFER_BUSY: "PDF 生成服务繁忙，请稍后重试。",
  REQUEST_TOO_LARGE: "拼装控件数据过大，请适当精简后重试。",
  PROCESSING_BUSY: "PDF 处理繁忙，请稍后重试。",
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
    const msg =
      (problem.code && ERROR_MESSAGES[problem.code]) ||
      problem.detail ||
      `导出 PDF 失败（HTTP ${response.status}）。`;
    throw new Error(problem.traceId ? `${msg}（追踪号 ${problem.traceId}）` : msg);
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
