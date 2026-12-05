export type PdfFormat = "ACROFORM" | "XFA" | "HYBRID_XFA" | "PLAIN";

export interface Health {
  features: {
    writeEnabled: boolean;
    signingEnabled: boolean;
    acceptsPlacement: boolean;
  };
}

export interface SignaturePlacement {
  pageIndex: number;
  rect: readonly [number, number, number, number];
}

export type MockStampLocateMode = "AUTO" | "UNSIGNED_FIELD" | "KEYWORD" | "PLACEMENT";

export interface MockStampOptions {
  locateMode?: MockStampLocateMode;
  stampKey?: string;
  allPage?: boolean;
  placement?: SignaturePlacement;
  attachSignature?: boolean;
  signatureFieldName?: string;
  sealText?: string;
  sealSubText?: string;
  signerName?: string;
  reason?: string;
  location?: string;
  stampWidth?: number;
  stampHeight?: number;
}

export interface StreamHighlight {
  pageNumber: number;
  rect: readonly [number, number, number, number];
  kind: StreamEvent["type"];
}

export interface StreamBaseline {
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface StreamTextEvent {
  index: number;
  type: "TEXT";
  text: string;
  baseline: StreamBaseline;
  rect: readonly [number, number, number, number];
  fontName: string | null;
  fontSize: number | null;
  rawContent?: string | null;
}

export interface StreamImageEvent {
  index: number;
  type: "IMAGE";
  resourceName: string | null;
  inline: boolean;
  baseline: null;
  rect: readonly [number, number, number, number];
  pixelWidth: number | null;
  pixelHeight: number | null;
  rawContent?: string | null;
}

export interface StreamLineEvent {
  index: number;
  type: "LINE" | "PATH";
  baseline: null;
  rect: readonly [number, number, number, number];
  segments: readonly (readonly number[])[];
  closed: boolean;
  stroke: boolean;
  fill: boolean;
  lineWidth: number | null;
  segmentsTruncated: boolean;
  shape?: "CURVE" | "RECTANGLE" | "POLYGON" | "LINE" | "POLYLINE";
  clip?: boolean;
  pattern?: boolean;
  fillRule?: number | null;
  clipRule?: number | null;
  rawContent?: string | null;
}

export interface StreamObjectEvent {
  index: number;
  type: "ANNOTATION" | "WIDGET" | "SHADING" | "XOBJECT";
  baseline: null;
  rect: StreamHighlight["rect"] | null;
  subtype: string | null;
  name: string | null;
  value?: string | null;
  rawContent?: string | null;
}

export type StreamEvent = StreamTextEvent | StreamImageEvent | StreamLineEvent | StreamObjectEvent;

export interface StreamPage {
  pageNumber: number;
  width: number;
  height: number;
  events: StreamEvent[];
  contentStream: string;
  contentStreamByteLength: number | null;
  contentStreamTruncated: boolean;
}

export interface PdfStreamResult {
  sha256: string;
  pageCount: number;
  totalEvents: number;
  eventsTruncated: boolean;
  pages: StreamPage[];
}

export interface XfaEntry {
  path: string;
  name: string;
  value: string;
}

export interface XfaPacket {
  name: string;
  byteLength: number;
  xml: string;
  truncated: boolean;
}

export type XfaBindMatch = "once" | "dataRef" | "global" | "none";

export interface XfaTemplateField {
  nodePath: string;
  somPath: string;
  name: string;
  tag: "field" | "exclGroup";
  uiKind: string;
  caption: string;
  bindMatch: XfaBindMatch;
  bindRef: string | null;
  dataPattern: string | null;
  defaultValue: string | null;
  valueType: string | null;
  editableValue: boolean;
  presence: string;
  access: string;
}

export interface XfaBindingChange {
  nodePath: string;
  expectedName: string;
  name: string;
  bindMatch: XfaBindMatch;
  bindRef: string | null;
  dataPattern: string | null;
  updateDefaultValue: boolean;
  defaultValue: string | null;
}

export interface PdfXfaResult {
  sha256: string;
  present: boolean;
  dataRoot: string | null;
  dataXml: string | null;
  dataXmlTruncated: boolean;
  entries: XfaEntry[];
  entriesTruncated: boolean;
  packets: XfaPacket[];
  templateEditable?: boolean;
  templateFields?: XfaTemplateField[];
  templateFieldsTruncated?: boolean;
}

export type FieldValue = string | boolean;

export interface Field {
  fullName: string;
  kind: "TEXT" | "CHECKBOX" | "RADIO" | "SELECT" | "SIGNATURE" | "UNSUPPORTED";
  value: FieldValue | null;
  readOnly: boolean;
  required: boolean;
  multiline: boolean;
  maxLength: number | null;
  options: { value: string; label: string }[];
  widgets: { pageIndex: number; rect: number[] }[];
}

export interface InspectResult {
  name: string;
  sha256: string;
  byteLength: number;
  pageCount: number;
  format: PdfFormat;
  hasSignature: boolean;
  editable: boolean;
  reason: string | null;
  fields: Field[];
  warnings: string[];
  capabilities: {
    canEdit: boolean;
    canSign: boolean;
    canPlaceSignature: boolean;
    canVerify: boolean;
  };
}

export type VerificationState =
  | "UNSIGNED"
  | "SIGNATURE_DETECTED"
  | "INTEGRITY_ONLY"
  | "VERIFIED"
  | "REJECTED"
  | "VERIFIER_UNAVAILABLE";

export type VerificationMode = "NONE" | "LOCAL" | "EXTERNAL";

export type CertificateStatus = "TRUSTED" | "UNTRUSTED" | "EXPIRED" | "INVALID";

export interface SignatureDetail {
  fieldName: string;
  signerName: string | null;
  issuerName: string | null;
  signedAt: string | null;
  integrityValid: boolean;
  coversWholeDocument: boolean;
  revision: number;
  totalRevisions: number;
  digestAlgorithm: string | null;
  encryptionAlgorithm: string | null;
  reason: string | null;
  location: string | null;
  certificateStatus: CertificateStatus;
  certNotBefore: string | null;
  certNotAfter: string | null;
  failureReason: string | null;
}

export interface VerifyResult {
  sha256: string;
  pageCount: number;
  hasSignature: boolean;
  state: VerificationState;
  mode: VerificationMode;
  signatures: SignatureDetail[];
  checkedAt: string;
}

export interface BinaryPdfResult {
  bytes: Uint8Array;
  sha256: string;
  pageCount: number;
  signatureState: VerificationState | null;
  filename: string;
}

export interface MockStampResult extends BinaryPdfResult {
  stampMode: string | null;
  stampPage: number | null;
  allPages: boolean;
}

export interface Problem {
  code?: string;
  traceId?: string;
  errors?: { fullName: string; code: string }[];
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

async function request(path: string, init: RequestInit = {}): Promise<Response> {
  const headers = new Headers(init.headers);
  if (!headers.has("Accept")) {
    headers.set("Accept", "application/json, application/problem+json");
  }
  headers.set("X-Requested-With", "XMLHttpRequest");
  const response = await fetch(`/api/v1${path}`, {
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

export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  const response = await request(path, init);
  return (await response.json()) as T;
}

// Blob 构造本身会复制数据，无需先在主线程做一次 Uint8Array 全量拷贝。
// 注意：PDF.js 仍必须传副本（Worker transfer 会 detach 缓冲区），此处仅用于上传。
function pdfBlob(bytes: Uint8Array) {
  return new Blob([bytes as BlobPart], { type: "application/pdf" });
}

function parseFilename(disposition: string | null, fallback: string) {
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

async function readBinaryResult(
  response: Response,
  fallbackFilename: string,
): Promise<BinaryPdfResult> {
  const buffer = await response.arrayBuffer();
  const pageCount = Number.parseInt(response.headers.get("X-Pdf-Page-Count") ?? "0", 10);
  const signatureHeader = response.headers.get("X-Pdf-Signature-State") as VerificationState | null;
  return {
    bytes: new Uint8Array(buffer),
    sha256: response.headers.get("X-Pdf-Sha256") ?? "",
    pageCount: Number.isFinite(pageCount) ? pageCount : 0,
    signatureState: signatureHeader,
    filename: parseFilename(response.headers.get("Content-Disposition"), fallbackFilename),
  };
}

export async function inspectPdf(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
): Promise<InspectResult> {
  const form = new FormData();
  form.append("file", pdfBlob(bytes), filename);
  return api<InspectResult>("/pdf/inspect", { method: "POST", body: form, signal });
}

export async function inspectPdfStream(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
): Promise<PdfStreamResult> {
  const form = new FormData();
  form.append("file", pdfBlob(bytes), filename);
  return api<PdfStreamResult>("/pdf/stream", { method: "POST", body: form, signal });
}

export async function inspectPdfXfa(
  bytes: Uint8Array,
  filename: string,
  signal?: AbortSignal,
): Promise<PdfXfaResult> {
  const form = new FormData();
  form.append("file", pdfBlob(bytes), filename);
  return api<PdfXfaResult>("/pdf/xfa", { method: "POST", body: form, signal });
}

export async function editPdfXfaTemplate(
  bytes: Uint8Array,
  filename: string,
  changes: XfaBindingChange[],
  signal?: AbortSignal,
): Promise<BinaryPdfResult> {
  const form = new FormData();
  form.append("file", pdfBlob(bytes), filename);
  form.append(
    "changes",
    new Blob([JSON.stringify({ changes })], { type: "application/json" }),
    "changes.json",
  );
  const response = await request("/pdf/xfa/template", {
    method: "POST",
    body: form,
    headers: { Accept: "application/pdf, application/problem+json" },
    signal,
  });
  return readBinaryResult(response, filename);
}

export async function editPdf(
  bytes: Uint8Array,
  filename: string,
  changes: { fullName: string; value: FieldValue }[],
  signal?: AbortSignal,
): Promise<BinaryPdfResult> {
  const form = new FormData();
  form.append("file", pdfBlob(bytes), filename);
  form.append(
    "changes",
    new Blob([JSON.stringify({ changes })], { type: "application/json" }),
    "changes.json",
  );
  const response = await request("/pdf/edit", {
    method: "POST",
    body: form,
    headers: { Accept: "application/pdf, application/problem+json" },
    signal,
  });
  return readBinaryResult(response, filename);
}

export async function signPdf(
  bytes: Uint8Array,
  filename: string,
  placement?: SignaturePlacement,
  signal?: AbortSignal,
): Promise<BinaryPdfResult> {
  const form = new FormData();
  form.append("file", pdfBlob(bytes), filename);
  if (placement) {
    form.append(
      "placement",
      new Blob([JSON.stringify(placement)], { type: "application/json" }),
      "placement.json",
    );
  }
  const response = await request("/pdf/sign", {
    method: "POST",
    body: form,
    headers: { Accept: "application/pdf, application/problem+json" },
    signal,
  });
  return readBinaryResult(response, filename);
}

export async function mockStampPdf(
  bytes: Uint8Array,
  filename: string,
  options: MockStampOptions,
  sealImage?: File | Blob | null,
  signal?: AbortSignal,
): Promise<MockStampResult> {
  const form = new FormData();
  form.append("file", pdfBlob(bytes), filename);
  form.append(
    "options",
    new Blob([JSON.stringify(options)], { type: "application/json" }),
    "options.json",
  );
  if (sealImage) {
    form.append("sealImage", sealImage, sealImage instanceof File ? sealImage.name : "seal.png");
  }
  const response = await request("/pdf/mock-stamp", {
    method: "POST",
    body: form,
    headers: { Accept: "application/pdf, application/problem+json" },
    signal,
  });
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
): Promise<VerifyResult> {
  const form = new FormData();
  form.append("file", pdfBlob(bytes), filename);
  return api<VerifyResult>("/pdf/verify", { method: "POST", body: form, signal });
}

const messages: Record<string, string> = {
  BAD_REQUEST: "请求参数不完整或格式不正确。",
  NOT_FOUND: "请求的接口不可用。",
  REQUEST_TOO_LARGE: "提交的字段或参数数据超过大小上限。",
  PDF_TOO_LARGE: "PDF 超过允许的文件大小（上限 25 MiB）。",
  PDF_ENCRYPTED: "暂不支持加密 PDF。",
  PDF_INVALID: "PDF 已损坏或包含不支持的结构。",
  PAGE_LIMIT: "PDF 页数超过上限（150 页）。",
  PROCESSING_BUSY: "PDF 处理繁忙，请稍后重试。",
  PROCESSING_TIMEOUT: "PDF 处理超过时限。",
  TRANSFER_BUSY: "PDF 传输繁忙，请稍后重试。",
  DEPENDENCY_UNAVAILABLE: "服务暂不可用，请稍后重试。",
  WRITE_DISABLED: "当前环境已关闭 PDF 编辑与签章写入。",
  DOCUMENT_READ_ONLY: "此 PDF 为只读，无法执行编辑或签章。",
  FIELD_VALIDATION_FAILED: "部分字段未通过校验，未生成修改后的 PDF。",
  PDF_FONT_UNAVAILABLE: "服务端配置的 PDF 字体不可用。",
  FONT_MISSING_GLYPH: "PDF 字体缺少所需字符。",
  INVALID_TEXT: "文字为空、超长或含有不支持的换行或控制字符。",
  UNKNOWN_OPTION: "所选值已不可用。",
  UNKNOWN_OR_READ_ONLY_FIELD: "字段不存在或为只读。",
  APPEARANCE_UNAVAILABLE: "无法生成可重开的字段外观。",
  SAVED_VALUE_MISMATCH: "重开 PDF 后的值与提交值不符。",
  XFA_TEMPLATE_UNAVAILABLE: "当前 PDF 未包含可编辑的 XFA 模板分包。",
  INVALID_XFA_BINDING: "部分 XFA 字段绑定参数格式无效或与原模板不匹配。",
  SIGNING_DISABLED: "当前未开放签章服务。",
  INVALID_SIGN_PLACEMENT: "章位超出页面边界，或当前签章平台不支持指定章位。",
  SIGN_NOT_EXECUTED: "签章平台确认未执行本次签章。",
  SIGN_PROVIDER_UNAVAILABLE: "签章平台暂不可用，请稍后重试。",
  SIGN_OUTCOME_UNKNOWN: "签章结果未能确认，请稍后核实。",
  SIGN_RESULT_INVALID: "签章返回的 PDF 结构或签名校验未通过。",
  SIGN_RESULT_TOO_LARGE: "签章返回的 PDF 超过大小上限。",
  SIGN_VERIFICATION_FAILED: "指定验签服务拒绝了此签章结果。",
  SIGN_VERIFIER_UNAVAILABLE: "指定验签服务暂不可用，请稍后重试。",
  STAMP_KEYWORD_NOT_FOUND: "未在 PDF 文本中找到指定的盖章关键字。",
  NO_UNSIGNED_SIGNATURE_FIELD: "当前 PDF 中没有可用的未签名签名域。",
  INVALID_SEAL_IMAGE: "印章图片格式无效或超过 2 MiB 上限，仅支持 PNG/JPEG。",
  MOCK_STAMP_FAILED: "模拟盖章处理失败，请重试。",
};

export function problemText(code: string) {
  return messages[code] ?? code;
}

export function errorText(error: unknown) {
  if (!(error instanceof RequestError)) return "无法连接服务，请稍后重试。";
  const { code, traceId } = error.problem;
  const detail = code ? problemText(code) : `请求失败（${error.status}）。`;
  return traceId ? `${detail} 追踪号 ${traceId}` : detail;
}
