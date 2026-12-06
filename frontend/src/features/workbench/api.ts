import { fetchWithDefaults, readPdfResponseHeaders, RequestError, type Problem } from "@/lib/http";
import type {
  BinaryPdfResult,
  FieldValue,
  InspectResult,
  MockStampOptions,
  MockStampResult,
  PdfStreamResult,
  PdfXfaResult,
  SignaturePlacement,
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

async function readBinaryResult(
  response: Response,
  fallbackFilename: string,
): Promise<BinaryPdfResult> {
  const result = await readPdfResponseHeaders(response, fallbackFilename);
  return {
    ...result,
    signatureState: result.signatureState as VerificationState | null,
    cached: response.headers.get("X-Pdf-Cached") === "true",
  };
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

export async function inspectPdf(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
  cacheKey?: string,
): Promise<InspectResult> {
  const response = await requestWithPdf("/pdf/inspect", bytes, filename, cacheKey, undefined, {
    signal,
  });
  return (await response.json()) as InspectResult;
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
  return (await response.json()) as PdfStreamResult;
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
  return (await response.json()) as PdfXfaResult;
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
  return (await response.json()) as VerifyResult;
}
