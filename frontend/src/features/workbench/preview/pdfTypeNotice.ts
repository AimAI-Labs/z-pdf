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
  description: string;
}

const CROSS_REF_LABELS: Record<string, string> = {
  XREF_TABLE: "传统交叉引用表",
  XREF_STREAM: "交叉引用流",
  HYBRID: "混合交叉引用",
};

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
    return {
      tone: "info",
      title: `动态 XFA 表单${versionSuffix}`,
      description: appendProducerSuffix("由 XFA 模板与数据动态生成页面（只读预览）。", versionInfo),
    };
  }
  if (xfaFallback) {
    return {
      tone: "warn",
      title: `动态 XFA 表单（已降级）${versionSuffix}`,
      description: appendProducerSuffix(
        "动态版式无法渲染，当前显示 PDF 内置页面（只读）。",
        versionInfo,
      ),
    };
  }
  if (
    pdfFormat === "HYBRID_XFA" ||
    (pdfFormat === "XFA" && hasAcroForm) ||
    (!pdfFormat && hasXfa && hasAcroForm)
  ) {
    return {
      tone: "neutral",
      title: `混合 XFA 表单${versionSuffix}`,
      description: appendProducerSuffix(
        "同时包含 XFA 数据流与 AcroForm 控件，当前显示 PDF 内置页面（只读）。",
        versionInfo,
      ),
    };
  }
  if (pdfFormat === "XFA" || (!pdfFormat && hasXfa)) {
    return {
      tone: "neutral",
      title: `静态 XFA 表单${versionSuffix}`,
      description: appendProducerSuffix(
        "未启用动态版式，当前显示 PDF 内置页面（只读）。",
        versionInfo,
      ),
    };
  }
  if (pdfFormat === "ACROFORM" || (!pdfFormat && hasAcroForm)) {
    if (hasSignature) {
      return {
        tone: "warn",
        title: `AcroForm 表单（含数字签名）${versionSuffix}`,
        description: appendProducerSuffix("检测到数字签名，表单字段为只读。", versionInfo),
      };
    }
    if (!inspected) {
      return {
        tone: "neutral",
        title: `AcroForm 表单（本地预览）${versionSuffix}`,
        description: "检测到 AcroForm 表单控件，解析后可查看与编辑字段。",
      };
    }
    if (editable) {
      return {
        tone: "info",
        title: `AcroForm 表单${versionSuffix}`,
        description: appendProducerSuffix("标准交互式表单 PDF，支持字段编辑与签章。", versionInfo),
      };
    }
    return {
      tone: "neutral",
      title: `AcroForm 表单（只读）${versionSuffix}`,
      description: appendProducerSuffix(
        "包含 AcroForm 表单字段，当前文档为只读状态。",
        versionInfo,
      ),
    };
  }
  if (hasSignature) {
    return {
      tone: "warn",
      title: `普通 PDF（含数字签名）${versionSuffix}`,
      description: appendProducerSuffix(
        "无表单字段，文档包含数字签名，支持验签与内容流查看。",
        versionInfo,
      ),
    };
  }
  if (!inspected) {
    return {
      tone: "neutral",
      title: `普通 PDF（本地预览）${versionSuffix}`,
      description: "仅在浏览器本地渲染，尚未解析服务端结构与签章信息。",
    };
  }
  return {
    tone: "neutral",
    title: `普通 PDF${versionSuffix}`,
    description: appendProducerSuffix(
      "标准文档页面（无表单字段），支持预览、内容流排查与签章。",
      versionInfo,
    ),
  };
}
