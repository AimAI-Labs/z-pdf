export interface Problem {
  code?: string;
  detail?: string;
  traceId?: string;
  errors?: { fullName: string; code: string }[];
  editIndex?: number;
  pageIndex?: number;
}

export class RequestError extends Error {
  readonly status: number;
  readonly problem: Problem;

  constructor(status: number, problem: Problem) {
    super(problem.code ?? `HTTP ${status}`);
    this.status = status;
    this.problem = problem;
  }
}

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

export async function fetchWithDefaults(url: string, init: RequestInit = {}): Promise<Response> {
  const headers = new Headers(init.headers);
  if (!headers.has("Accept")) {
    headers.set("Accept", "application/json, application/problem+json");
  }
  headers.set("X-Requested-With", "XMLHttpRequest");
  const response = await fetch(url, {
    ...init,
    headers,
    credentials: "same-origin",
    cache: "no-store",
  });
  if (!response.ok) {
    const problem = (await response.json().catch(() => ({}))) as Problem;
    throw new RequestError(response.status, problem);
  }
  return response;
}

export async function readPdfResponseHeaders(response: Response, fallbackFilename: string) {
  const buffer = await response.arrayBuffer();
  const pageCount = Number.parseInt(response.headers.get("X-Pdf-Page-Count") ?? "0", 10);
  return {
    bytes: new Uint8Array(buffer),
    sha256: response.headers.get("X-Pdf-Sha256") ?? "",
    pageCount: Number.isFinite(pageCount) ? pageCount : 0,
    signatureState: response.headers.get("X-Pdf-Signature-State"),
    filename: parseFilename(response.headers.get("Content-Disposition"), fallbackFilename),
  };
}
