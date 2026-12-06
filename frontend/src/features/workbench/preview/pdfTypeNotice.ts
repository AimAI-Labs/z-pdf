import type { InfoNoticeTone } from "@/components/ui/InfoNotice.vue";
import type { PdfDocument } from "@/lib/pdfjs";
import type { PdfFormat } from "../api";

export interface PdfTypeNoticeParams {
  pdfDocument?: PdfDocument;
  loadError?: string;
  pdfVersion: string;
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

export function resolvePdfTypeNotice(params: PdfTypeNoticeParams): PdfTypeNotice | null {
  const {
    pdfDocument: doc,
    loadError,
    pdfVersion,
    xfaFallback,
    hasAcroForm,
    hasXfa,
    pdfFormat,
    hasSignature,
    inspected,
    editable,
  } = params;

  if (!doc || loadError) return null;
  const versionSuffix = pdfVersion ? ` · PDF ${pdfVersion}` : "";

  if (doc.isPureXfa) {
    return {
      tone: "info",
      title: `动态 XFA 表单${versionSuffix}`,
      description: "由 XFA 模板与数据动态生成页面（只读预览）。",
    };
  }
  if (xfaFallback) {
    return {
      tone: "warn",
      title: `动态 XFA 表单（已降级）${versionSuffix}`,
      description: "动态版式无法渲染，当前显示 PDF 内置页面（只读）。",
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
      description: "同时包含 XFA 数据流与 AcroForm 控件，当前显示 PDF 内置页面（只读）。",
    };
  }
  if (pdfFormat === "XFA" || (!pdfFormat && hasXfa)) {
    return {
      tone: "neutral",
      title: `静态 XFA 表单${versionSuffix}`,
      description: "未启用动态版式，当前显示 PDF 内置页面（只读）。",
    };
  }
  if (pdfFormat === "ACROFORM" || (!pdfFormat && hasAcroForm)) {
    if (hasSignature) {
      return {
        tone: "warn",
        title: `AcroForm 表单（含数字签名）${versionSuffix}`,
        description: "检测到数字签名，表单字段为只读。",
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
        description: "标准交互式表单 PDF，支持字段编辑与签章。",
      };
    }
    return {
      tone: "neutral",
      title: `AcroForm 表单（只读）${versionSuffix}`,
      description: "包含 AcroForm 表单字段，当前文档为只读状态。",
    };
  }
  if (hasSignature) {
    return {
      tone: "warn",
      title: `普通 PDF（含数字签名）${versionSuffix}`,
      description: "无表单字段，文档包含数字签名，支持验签与内容流查看。",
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
    description: "标准文档页面（无表单字段），支持预览、内容流排查与签章。",
  };
}
