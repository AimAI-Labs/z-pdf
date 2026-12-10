import type { InfoNoticeTone } from "@/components/ui/InfoNotice.vue";
import type { PdfDocument } from "@/lib/pdfjs";
import type { PdfFormat, PdfVersionInfo } from "../api";

export interface PdfTypeNoticeParams {
  pdfDocument?: PdfDocument;
  loadError?: string;
  pdfVersion: string;
  versionInfo?: PdfVersionInfo | null;
  xfaFallback: boolean;
  hasAcroForm: boolean;
  hasXfa: boolean;
  pdfFormat?: PdfFormat;
  hasSignature?: boolean;
  inspected?: boolean;
  editable?: boolean;
}

export interface PdfTypeNotice {
  tone: InfoNoticeTone;
  title: string;
  summary: string;
  description: string;
}

export const CROSS_REF_LABELS: Record<string, string> = {
  XREF_TABLE: "传统交叉引用表",
  XREF_STREAM: "交叉引用流",
  HYBRID: "混合交叉引用",
};

const PDF_DATE_PATTERN =
  /^(?:D:)?(\d{4})(\d{2})?(\d{2})?(\d{2})?(\d{2})?(\d{2})?(?:([Zz])|([+-])(\d{2})(?:'?(\d{2})'?)?)?$/;

export function formatPdfDate(raw?: string | null): { formatted: string; raw: string } | null {
  const trimmed = raw?.trim();
  if (!trimmed) return null;
  const match = PDF_DATE_PATTERN.exec(trimmed);
  if (!match) {
    return { formatted: trimmed, raw: trimmed };
  }
  const [, year, month, day, hour, minute, second, zulu, sign, tzHour, tzMinute] = match;
  const datePart = [year, month ?? "01", day ?? "01"].join("-");
  const timePart = hour !== undefined ? ` ${[hour, minute ?? "00", second ?? "00"].join(":")}` : "";
  let tzPart = "";
  if (zulu) {
    tzPart = " (UTC)";
  } else if (sign && tzHour) {
    tzPart = ` (UTC${sign}${tzHour}:${tzMinute ?? "00"})`;
  }
  return {
    formatted: `${datePart}${timePart}${tzPart}`,
    raw: trimmed,
  };
}

function buildNotice(
  tone: InfoNoticeTone,
  title: string,
  summary: string,
  versionInfo?: PdfVersionInfo | null,
  includeProducer = true,
): PdfTypeNotice {
  return {
    tone,
    title,
    summary,
    description: includeProducer ? appendProducerSuffix(summary, versionInfo) : summary,
  };
}

function formatDetailedVersionSuffix(
  pdfVersion: string,
  versionInfo?: PdfVersionInfo | null,
): string {
  const effective = versionInfo?.effectiveVersion || pdfVersion;
  if (!effective) return "";

  const details: string[] = [];
  if (versionInfo?.standardLabel) {
    details.push(versionInfo.standardLabel);
  }
  if (versionInfo?.extensions?.length) {
    details.push(...versionInfo.extensions);
  }
  if (versionInfo?.conformance) {
    details.push(versionInfo.conformance);
  }
  if (versionInfo?.xfaVersion) {
    details.push(versionInfo.xfaVersion);
  }
  if (
    versionInfo?.headerVersion &&
    versionInfo.catalogVersion &&
    versionInfo.headerVersion !== versionInfo.catalogVersion
  ) {
    details.push(`文件头 ${versionInfo.headerVersion}`);
  }
  if (versionInfo?.linearized) {
    details.push("线性化");
  }
  if (versionInfo?.crossRefType && CROSS_REF_LABELS[versionInfo.crossRefType]) {
    details.push(CROSS_REF_LABELS[versionInfo.crossRefType]!);
  }

  return details.length > 0
    ? ` · PDF ${effective}（${details.join(" · ")}）`
    : ` · PDF ${effective}`;
}

function appendProducerSuffix(description: string, versionInfo?: PdfVersionInfo | null): string {
  const producer = versionInfo?.producer?.trim();
  if (!producer) return description;
  const shortened = producer.length > 40 ? `${producer.slice(0, 40)}…` : producer;
  return `${description} 生成：${shortened}。`;
}

export function resolvePdfTypeNotice(params: PdfTypeNoticeParams): PdfTypeNotice | null {
  const {
    pdfDocument: doc,
    loadError,
    pdfVersion,
    versionInfo,
    xfaFallback,
    hasAcroForm,
    hasXfa,
    pdfFormat,
    hasSignature,
    inspected,
    editable,
  } = params;

  if (!doc || loadError) return null;
  const versionSuffix = formatDetailedVersionSuffix(pdfVersion, versionInfo);

  if (doc.isPureXfa) {
    return buildNotice(
      "info",
      `动态 XFA 表单${versionSuffix}`,
      "由 XFA 模板与数据动态生成页面（只读预览）。",
      versionInfo,
    );
  }
  if (xfaFallback) {
    return buildNotice(
      "warn",
      `动态 XFA 表单（已降级）${versionSuffix}`,
      "动态版式无法渲染，当前显示 PDF 内置页面（只读）。",
      versionInfo,
    );
  }
  if (
    pdfFormat === "HYBRID_XFA" ||
    (pdfFormat === "XFA" && hasAcroForm) ||
    (!pdfFormat && hasXfa && hasAcroForm)
  ) {
    return buildNotice(
      "neutral",
      `混合 XFA 表单${versionSuffix}`,
      "同时包含 XFA 数据流与 AcroForm 控件，当前显示 PDF 内置页面（只读）。",
      versionInfo,
    );
  }
  if (pdfFormat === "XFA" || (!pdfFormat && hasXfa)) {
    return buildNotice(
      "neutral",
      `静态 XFA 表单${versionSuffix}`,
      "未启用动态版式，当前显示 PDF 内置页面（只读）。",
      versionInfo,
    );
  }
  if (pdfFormat === "ACROFORM" || (!pdfFormat && hasAcroForm)) {
    if (hasSignature) {
      return buildNotice(
        "warn",
        `AcroForm 表单（含数字签名）${versionSuffix}`,
        "检测到数字签名，表单字段为只读。",
        versionInfo,
      );
    }
    if (!inspected) {
      return buildNotice(
        "neutral",
        `AcroForm 表单（本地预览）${versionSuffix}`,
        "检测到 AcroForm 表单控件，解析后可查看与编辑字段。",
        versionInfo,
        false,
      );
    }
    if (editable) {
      return buildNotice(
        "info",
        `AcroForm 表单${versionSuffix}`,
        "标准交互式表单 PDF，支持字段编辑与签章。",
        versionInfo,
      );
    }
    return buildNotice(
      "neutral",
      `AcroForm 表单（只读）${versionSuffix}`,
      "包含 AcroForm 表单字段，当前文档为只读状态。",
      versionInfo,
    );
  }
  if (hasSignature) {
    return buildNotice(
      "warn",
      `普通 PDF（含数字签名）${versionSuffix}`,
      "无表单字段，文档包含数字签名，支持验签与内容流查看。",
      versionInfo,
    );
  }
  if (!inspected) {
    return buildNotice(
      "neutral",
      `普通 PDF（本地预览）${versionSuffix}`,
      "仅在浏览器本地渲染，尚未解析服务端结构与签章信息。",
      versionInfo,
      false,
    );
  }
  return buildNotice(
    "neutral",
    `普通 PDF${versionSuffix}`,
    "标准文档页面（无表单字段），支持预览、内容流排查与签章。",
    versionInfo,
  );
}
