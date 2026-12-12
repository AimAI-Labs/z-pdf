import { RequestError } from "@/lib/http";

const messages: Record<string, string> = {
  BAD_REQUEST: "请求参数不完整或格式不正确。",
  NOT_FOUND: "请求的接口不可用。",
  REQUEST_TOO_LARGE: "提交的字段或参数数据超过大小上限。",
  PDF_TOO_LARGE: "PDF 超过允许的文件大小（上限 25 MiB）。",
  PDF_CACHE_MISS: "服务端缓存已过期，请重新上传文档。",
  PDF_CACHE_BUSY: "该缓存文件正在处理中，请稍后重试。",
  PDF_ENCRYPTED: "暂不支持加密 PDF。",
  PDF_WRITE_FAILED: "PDF 写出或清洗复检失败，未替换原文档。",
  PDF_INVALID: "PDF 已损坏或包含不支持的结构。",
  PAGE_FORM_MISMATCH: "无法完整保留表单字段，已取消页面操作。",
  DUPLICATE_FORM_FIELDS: "合并文件含同名表单字段，请先重命名或展平相应字段。",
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
  AMBIGUOUS_TEXT_BLOCK: "无法完整定位原文，已停止写入以保护相邻文字。请缩小编辑范围后重试。",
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
  UNSUPPORTED_OS: "当前仅支持在 Windows 本地环境打开缓存目录。",
  LOCAL_ACCESS_ONLY: "打开缓存目录仅限本机回环请求访问。",
  CACHE_DISABLED: "当前环境未开启服务端磁盘缓存。",
};

export function problemText(code: string): string {
  return messages[code] ?? code;
}

export function errorText(error: unknown): string {
  if (!(error instanceof RequestError)) return "无法连接服务，请稍后重试。";
  const { code, traceId } = error.problem;
  const detail = code ? problemText(code) : `请求失败（${error.status}）。`;
  return traceId ? `${detail} 追踪号 ${traceId}` : detail;
}
