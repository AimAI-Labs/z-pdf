import { fetchWithDefaults, readPdfResponseHeaders, RequestError, type Problem } from "@/lib/http";
import type {
  BinaryPdfResult,
  FieldValue,
  InspectResult,
  MockStampOptions,
  MockStampResult,
  PageOperateRequest,
  PdfCosNodeResult,
  PdfCosRootResult,
  PdfLayersResult,
  PdfPreflightResult,
  PdfRawStreamResult,
  PdfResourcesResult,
  PdfStreamResult,
  PdfTransformOptions,
  PdfXfaResult,
  RecentPdf,
  RecentPdfList,
  SignaturePlacement,
  TextEditChange,
  TextEditResult,
  VerificationState,
  VerifyResult,
  XfaBindingChange,
} from "./types";

export { errorText, problemText } from "./problems";
export { RequestError, type Problem };
export * from "./types";

async function request(path: string, init: RequestInit = {}): Promise<Response> {
  return fetchWithDefaults(`/api/v1${path}`, init);
}

export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  const response = await request(path, init);
  return (await response.json()) as T;
}

// Blob 构造本身会复制数据，无需先在主线程做一次 Uint8Array 全量拷贝。
// 注意：PDF.js 仍必须传副本（Worker transfer 会 detach 缓冲区），此处仅用于上传。
function pdfBlob(bytes: Uint8Array) {
  return new Blob([bytes as BlobPart], { type: "application/pdf" });
}

export async function computePdfSha256(bytes: Uint8Array): Promise<string | undefined> {
  if (typeof crypto === "undefined" || !crypto.subtle) {
    return undefined;
  }
  try {
    let buffer: ArrayBuffer;
    if (bytes.buffer instanceof ArrayBuffer) {
      buffer =
        bytes.byteOffset === 0 && bytes.byteLength === bytes.buffer.byteLength
          ? bytes.buffer
          : bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
    } else {
      const copy = new Uint8Array(bytes.byteLength);
      copy.set(bytes);
      buffer = copy.buffer;
    }
    const digest = await crypto.subtle.digest("SHA-256", buffer);
    return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join(
      "",
    );
  } catch {
    return undefined;
  }
}

async function readBinaryResult(
  response: Response,
  fallbackFilename: string,
): Promise<BinaryPdfResult> {
  const result = await readPdfResponseHeaders(response, fallbackFilename);
  return {
    ...result,
    signatureState: result.signatureState as VerificationState | null,
    cached: response.headers.get("X-Pdf-Cached") === "true",
    cacheHit: response.headers.get("X-Pdf-Cache-Hit") === "true",
  };
}

async function readJsonResult<T extends { cacheHit?: boolean }>(response: Response): Promise<T> {
  const data = (await response.json()) as T;
  if (response.headers.get("X-Pdf-Cache-Hit") === "true" && !data.cacheHit) {
    return { ...data, cacheHit: true };
  }
  return data;
}

async function requestWithPdf(
  path: string,
  bytes: Uint8Array,
  filename: string,
  cacheKey?: string,
  appendExtra?: (form: FormData) => void,
  init: RequestInit = {},
): Promise<Response> {
  const buildForm = (useCache: boolean) => {
    const form = new FormData();
    if (useCache && cacheKey) {
      form.append("cacheKey", cacheKey);
      form.append("filename", filename);
    } else {
      form.append("file", pdfBlob(bytes), filename);
    }
    appendExtra?.(form);
    return form;
  };

  if (cacheKey) {
    try {
      return await request(path, { ...init, method: "POST", body: buildForm(true) });
    } catch (failure) {
      if (
        failure instanceof RequestError &&
        failure.problem.code === "PDF_CACHE_MISS" &&
        !init.signal?.aborted
      ) {
        return request(path, { ...init, method: "POST", body: buildForm(false) });
      }
      throw failure;
    }
  }
  return request(path, { ...init, method: "POST", body: buildForm(false) });
}

export async function fetchRecentPdfs(limit?: number, signal?: AbortSignal): Promise<RecentPdf[]> {
  const query =
    typeof limit === "number" && Number.isFinite(limit) && limit > 0
      ? `?limit=${encodeURIComponent(limit)}`
      : "";
  const data = await api<RecentPdfList>(`/pdf/recent${query}`, {
    signal,
  });
  return data.items ?? [];
}

export async function fetchCachedPdf(
  cacheKey: string,
  fallbackFilename: string,
  signal?: AbortSignal,
): Promise<BinaryPdfResult> {
  const response = await request(`/pdf/cache/${encodeURIComponent(cacheKey)}`, {
    headers: { Accept: "application/pdf, application/problem+json" },
    signal,
  });
  return readBinaryResult(response, fallbackFilename);
}

export async function deleteCachedPdf(
  cacheKey: string,
  signal?: AbortSignal,
): Promise<{ deleted: boolean }> {
  return api<{ deleted: boolean }>(`/pdf/cache/${encodeURIComponent(cacheKey)}`, {
    method: "DELETE",
    signal,
  });
}

export async function clearCachedPdfs(
  signal?: AbortSignal,
): Promise<{ deleted: number; skipped: number }> {
  return api<{ deleted: number; skipped: number }>("/pdf/cache", {
    method: "DELETE",
    signal,
  });
}

export async function inspectCachedPdf(
  cacheKey: string,
  filename: string,
  signal?: AbortSignal,
): Promise<InspectResult> {
  const form = new FormData();
  form.append("cacheKey", cacheKey);
  form.append("filename", filename);
  const response = await request("/pdf/inspect", {
    method: "POST",
    body: form,
    signal,
  });
  return readJsonResult<InspectResult>(response);
}

export async function inspectPdf(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
  cacheKey?: string,
  options: { recordRecent?: boolean } = {},
): Promise<InspectResult> {
  const path = options.recordRecent === false ? "/pdf/inspect?recordRecent=false" : "/pdf/inspect";
  const response = await requestWithPdf(path, bytes, filename, cacheKey, undefined, { signal });
  return readJsonResult<InspectResult>(response);
}

export async function inspectPdfStream(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<PdfStreamResult> {
  const response = await requestWithPdf("/pdf/stream", bytes, filename, cacheKey, undefined, {
    signal,
  });
  return readJsonResult<PdfStreamResult>(response);
}

export async function inspectPdfRawStream(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<PdfRawStreamResult> {
  const response = await requestWithPdf("/pdf/raw-stream", bytes, filename, cacheKey, undefined, {
    signal,
  });
  return readJsonResult<PdfRawStreamResult>(response);
}

export async function inspectPdfLayers(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<PdfLayersResult> {
  const response = await requestWithPdf("/pdf/layers", bytes, filename, cacheKey, undefined, {
    signal,
  });
  return readJsonResult<PdfLayersResult>(response);
}

export async function inspectPdfXfa(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<PdfXfaResult> {
  const response = await requestWithPdf("/pdf/xfa", bytes, filename, cacheKey, undefined, {
    signal,
  });
  return readJsonResult<PdfXfaResult>(response);
}

export async function editPdfXfaTemplate(
  bytes: Uint8Array,
  filename: string,
  changes: XfaBindingChange[],
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<BinaryPdfResult> {
  const response = await requestWithPdf(
    "/pdf/xfa/template",
    bytes,
    filename,
    cacheKey,
    (form) => {
      form.append(
        "changes",
        new Blob([JSON.stringify({ changes })], { type: "application/json" }),
        "changes.json",
      );
    },
    {
      headers: { Accept: "application/pdf, application/problem+json" },
      signal,
    },
  );
  return readBinaryResult(response, filename);
}

export async function editPdf(
  bytes: Uint8Array,
  filename: string,
  changes: { fullName: string; value: FieldValue }[],
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<BinaryPdfResult> {
  const response = await requestWithPdf(
    "/pdf/edit",
    bytes,
    filename,
    cacheKey,
    (form) => {
      form.append(
        "changes",
        new Blob([JSON.stringify({ changes })], { type: "application/json" }),
        "changes.json",
      );
    },
    {
      headers: { Accept: "application/pdf, application/problem+json" },
      signal,
    },
  );
  return readBinaryResult(response, filename);
}

export async function editPdfText(
  bytes: Uint8Array,
  filename: string,
  edits: TextEditChange[],
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<TextEditResult> {
  const response = await requestWithPdf(
    "/pdf/text-edit",
    bytes,
    filename,
    cacheKey,
    (form) => {
      form.append(
        "edits",
        new Blob([JSON.stringify({ edits })], { type: "application/json" }),
        "edits.json",
      );
    },
    {
      headers: { Accept: "application/pdf, application/problem+json" },
      signal,
    },
  );
  const base = await readBinaryResult(response, filename);
  const count = (name: string) => {
    const value = Number.parseInt(response.headers.get(name) ?? "", 10);
    return Number.isFinite(value) ? value : 0;
  };
  return {
    ...base,
    erased: count("X-Pdf-Text-Erased"),
    covered: count("X-Pdf-Text-Covered"),
    added: count("X-Pdf-Text-Added"),
    drawn: count("X-Pdf-Text-Drawn"),
    coverFallback: response.headers.get("X-Pdf-Text-Cover-Fallback") === "true",
    fontFallback: response.headers.get("X-Pdf-Text-Font-Fallback") === "true",
  };
}

export async function signPdf(
  bytes: Uint8Array,
  filename: string,
  placement?: SignaturePlacement,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<BinaryPdfResult> {
  const response = await requestWithPdf(
    "/pdf/sign",
    bytes,
    filename,
    cacheKey,
    (form) => {
      if (placement) {
        form.append(
          "placement",
          new Blob([JSON.stringify(placement)], { type: "application/json" }),
          "placement.json",
        );
      }
    },
    {
      headers: { Accept: "application/pdf, application/problem+json" },
      signal,
    },
  );
  return readBinaryResult(response, filename);
}

export async function mockStampPdf(
  bytes: Uint8Array,
  filename: string,
  options: MockStampOptions,
  sealImage?: File | Blob | null,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<MockStampResult> {
  const response = await requestWithPdf(
    "/pdf/mock-stamp",
    bytes,
    filename,
    cacheKey,
    (form) => {
      form.append(
        "options",
        new Blob([JSON.stringify(options)], { type: "application/json" }),
        "options.json",
      );
      if (sealImage) {
        form.append(
          "sealImage",
          sealImage,
          sealImage instanceof File ? sealImage.name : "seal.png",
        );
      }
    },
    {
      headers: { Accept: "application/pdf, application/problem+json" },
      signal,
    },
  );
  const base = await readBinaryResult(response, filename);
  const rawPage = Number.parseInt(response.headers.get("X-Pdf-Stamp-Page") ?? "", 10);
  return {
    ...base,
    signatureAdded: response.headers.get("X-Pdf-Signature-Added") === "true",
    stampMode: response.headers.get("X-Pdf-Stamp-Mode"),
    stampPage: Number.isFinite(rawPage) && rawPage > 0 ? rawPage : null,
    allPages: response.headers.get("X-Pdf-Stamp-All-Pages") === "true",
  };
}

export async function verifyPdf(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<VerifyResult> {
  const response = await requestWithPdf("/pdf/verify", bytes, filename, cacheKey, undefined, {
    signal,
  });
  return readJsonResult<VerifyResult>(response);
}

export async function inspectPdfResources(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<PdfResourcesResult> {
  const response = await requestWithPdf("/pdf/resources", bytes, filename, cacheKey, undefined, {
    signal,
  });
  return readJsonResult<PdfResourcesResult>(response);
}

export async function inspectPdfCosRoot(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<PdfCosRootResult> {
  const response = await requestWithPdf("/pdf/cos/root", bytes, filename, cacheKey, undefined, {
    signal,
  });
  return readJsonResult<PdfCosRootResult>(response);
}

export async function inspectPdfCosNode(
  bytes: Uint8Array,
  filename: string,
  objNum: number,
  genNum = 0,
  includeStream = false,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<PdfCosNodeResult> {
  const response = await requestWithPdf(
    "/pdf/cos/node",
    bytes,
    filename,
    cacheKey,
    (form) => {
      form.append("objNum", String(objNum));
      form.append("genNum", String(genNum));
      form.append("includeStream", String(includeStream));
    },
    { signal },
  );
  return readJsonResult<PdfCosNodeResult>(response);
}

export async function inspectPdfPreflight(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<PdfPreflightResult> {
  const response = await requestWithPdf("/pdf/preflight", bytes, filename, cacheKey, undefined, {
    signal,
  });
  return readJsonResult<PdfPreflightResult>(response);
}

export async function transformPdf(
  bytes: Uint8Array,
  filename: string,
  options: PdfTransformOptions,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<BinaryPdfResult> {
  const response = await requestWithPdf(
    "/pdf/transform",
    bytes,
    filename,
    cacheKey,
    (form) => {
      form.append(
        "options",
        new Blob([JSON.stringify(options)], { type: "application/json" }),
        "options.json",
      );
    },
    {
      headers: { Accept: "application/pdf, application/problem+json" },
      signal,
    },
  );
  return readBinaryResult(response, filename);
}

export async function operatePdfPages(
  bytes: Uint8Array,
  filename: string,
  payload: PageOperateRequest,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<BinaryPdfResult> {
  const response = await requestWithPdf(
    "/pdf/pages/operate",
    bytes,
    filename,
    cacheKey,
    (form) => {
      form.append(
        "request",
        new Blob([JSON.stringify(payload)], { type: "application/json" }),
        "request.json",
      );
    },
    {
      headers: { Accept: "application/pdf, application/problem+json" },
      signal,
    },
  );
  return readBinaryResult(response, filename);
}

export async function mergePdfFiles(
  files: ReadonlyArray<{ filename: string; bytes: Uint8Array }>,
  signal?: AbortSignal,
): Promise<BinaryPdfResult> {
  const form = new FormData();
  for (const item of files) {
    form.append("files", pdfBlob(item.bytes), item.filename);
  }
  const response = await request("/pdf/pages/merge", {
    method: "POST",
    body: form,
    headers: { Accept: "application/pdf, application/problem+json" },
    signal,
  });
  return readBinaryResult(response, "merged-sample.pdf");
}

export async function openCacheDir(signal?: AbortSignal): Promise<{ opened: boolean }> {
  return api<{ opened: boolean }>("/system/cache-dir/open", {
    method: "POST",
    signal,
  });
}
