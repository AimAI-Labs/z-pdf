export interface Version {
  versionId: string;
  versionNo: number;
  parentVersionId: string | null;
  kind: "ORIGINAL" | "EDITED" | "SIGNED";
  format: "ACROFORM" | "XFA" | "HYBRID_XFA" | "PLAIN";
  hasSignature: boolean;
  pageCount: number;
  byteLength: number;
  createdAt: string;
  templateKey: string | null;
  templateRevision: string | null;
}

export interface DocumentSummary {
  documentId: string;
  versionId: string;
  name: string;
  createdAt: string;
  format: Version["format"];
  currentVersion: Version;
  capabilities: {
    canRead: boolean;
    canEdit: boolean;
    canSign: boolean;
    canVerify: boolean;
    canPlaceSignature: boolean;
  };
}

export interface SignaturePlacement {
  pageIndex: number;
  rect: readonly [number, number, number, number];
}

export interface SigningAttempt {
  key: string;
  versionId: string;
  placement?: SignaturePlacement;
}

export interface Session {
  username: string;
  csrfHeader: string;
  csrfToken: string;
}

export interface Health {
  features: { writeEnabled: boolean; signingEnabled: boolean };
  identityMode: "OIDC" | "LOCAL" | "UNCONFIGURED";
}

export interface Page<T> {
  items: T[];
  nextCursor: string | null;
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

export interface FieldView {
  documentId: string;
  versionId: string;
  editable: boolean;
  reason: string | null;
  fields: Field[];
  warnings: string[];
}

export interface Problem {
  code?: string;
  traceId?: string;
  currentVersionId?: string;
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

export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers);
  headers.set("Accept", "application/json, application/problem+json");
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
  return (await response.json()) as T;
}

export function documentPath(id: string, versionId?: string) {
  const path = `/documents/${encodeURIComponent(id)}`;
  return versionId ? `${path}/versions/${encodeURIComponent(versionId)}` : path;
}

export function pagePath(path: string, cursor?: string | null, status?: string) {
  const query = new URLSearchParams();
  if (cursor) query.set("cursor", cursor);
  if (status) query.set("status", status);
  return query.size ? `${path}?${query}` : path;
}

export function writeHeaders(session: Session, json = true) {
  const headers = new Headers({ [session.csrfHeader]: session.csrfToken });
  if (json) headers.set("Content-Type", "application/json");
  return headers;
}

const messages: Record<string, string> = {
  UNAUTHENTICATED: "请先登录。",
  FORBIDDEN: "你的账号没有此操作权限，或会话已失效。",
  NOT_FOUND: "文档或版本不可用。",
  PDF_TOO_LARGE: "PDF 超过允许的文件大小。",
  PDF_ENCRYPTED: "暂不支持加密 PDF。",
  PDF_INVALID: "PDF 已损坏或包含不支持的结构。",
  PAGE_LIMIT: "PDF 页数超过上限。",
  PROCESSING_BUSY: "PDF 处理繁忙，请稍后重试。",
  PROCESSING_TIMEOUT: "PDF 处理超过时限。",
  TRANSFER_BUSY: "PDF 传输繁忙，请稍后重试。",
  DEPENDENCY_UNAVAILABLE: "服务暂不可用，请稍后重试。",
  WRITE_DISABLED: "文档写入已关闭。",
  DOCUMENT_LOCKED: "文档已被签章请求冻结。",
  DOCUMENT_READ_ONLY: "此版本为只读。",
  VERSION_CONFLICT: "当前版本已变更。草稿已保留，请先对照新版本。",
  FIELD_VALIDATION_FAILED: "部分字段未通过校验，未创建新版本。",
  PDF_FONT_UNAVAILABLE: "服务端配置的 PDF 字体不可用。",
  FONT_MISSING_GLYPH: "PDF 字体缺少所需字符。",
  INVALID_TEXT: "文字为空、超长或含有不支持的换行或控制字符。",
  UNKNOWN_OPTION: "所选值已不可用。",
  UNKNOWN_OR_READ_ONLY_FIELD: "字段不存在或为只读。",
  APPEARANCE_UNAVAILABLE: "无法生成可重开的字段外观。",
  SAVED_VALUE_MISMATCH: "重开 PDF 后的值与提交值不符。",
  TEMPLATE_EXTRACTION_FAILED: "已登记模板的字段提取失败。仍可查看 PDF。",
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
