import type {
  RecentPdf,
  SignatureKind,
  SignatureLocation,
  SignatureLocateMethod,
  SignaturePagePosition,
  SignatureRegionInfo,
} from "../types";

export interface LocateMethodMeta {
  label: string;
  shortLabel: string;
  tone: "ok" | "warn" | "neutral";
}

export const SIGNATURE_LOCATE_METHOD_META: Record<SignatureLocateMethod, LocateMethodMeta> = {
  PREEXISTING_FIELD: { label: "预置签名域", shortLabel: "预置域", tone: "ok" },
  KEYWORD_ANCHORED: { label: "关键字定位（推断）", shortLabel: "关键字", tone: "warn" },
  COORDINATE: { label: "坐标定位（新建签名域）", shortLabel: "坐标定位", tone: "ok" },
  PERFORATION_SEAL: { label: "骑缝章定位", shortLabel: "骑缝章", tone: "warn" },
  MULTI_PAGE_FIELD: { label: "多页同域签章", shortLabel: "多页同域", tone: "warn" },
  SIGNATURE_FIELD: { label: "固定坐标签名域", shortLabel: "签名域", tone: "neutral" },
  INVISIBLE: { label: "不可见签名", shortLabel: "不可见", tone: "neutral" },
  DOC_PERMS_ONLY: { label: "权限/认证签名字典", shortLabel: "权限签名", tone: "neutral" },
};

const FALLBACK_METHOD_META: LocateMethodMeta = {
  label: "已签名",
  shortLabel: "已签名",
  tone: "neutral",
};

export function getLocateMethodMeta(method: string): LocateMethodMeta {
  return (
    (SIGNATURE_LOCATE_METHOD_META as Record<string, LocateMethodMeta | undefined>)[method] ??
    FALLBACK_METHOD_META
  );
}

export const SIGNATURE_KIND_LABELS: Record<SignatureKind, string> = {
  APPROVAL: "审批签名",
  CERTIFICATION: "认证签名 (DocMDP)",
  USAGE_RIGHTS: "权限签名 (UR3)",
};

export const PAGE_POSITION_LABELS: Record<SignaturePagePosition, string> = {
  TOP_LEFT: "左上角",
  TOP_CENTER: "顶部居中",
  TOP_RIGHT: "右上角",
  MIDDLE_LEFT: "左侧中部",
  CENTER: "页面居中",
  MIDDLE_RIGHT: "右侧中部",
  BOTTOM_LEFT: "左下角",
  BOTTOM_CENTER: "底部居中",
  BOTTOM_RIGHT: "右下角",
  LEFT_EDGE: "左页边缘",
  RIGHT_EDGE: "右页边缘",
};

export function signatureAppearanceLabel(
  location: Pick<SignatureLocation, "visible" | "hasAppearance" | "hasSealImage">,
): string {
  if (!location.visible) return "无可视外观";
  if (location.hasSealImage) return "含印章图像";
  if (location.hasAppearance) return "可视外观";
  return "无外观流";
}

export function formatRegionPosition(region: SignatureRegionInfo): string {
  const pos = PAGE_POSITION_LABELS[region.pagePosition] ?? region.pagePosition;
  return `第 ${region.pageIndex + 1} 页 · ${pos} · ${region.width.toFixed(1)} × ${region.height.toFixed(1)} pt`;
}

export function formatRecentSignatureTags(
  pdf: Pick<RecentPdf, "hasSignature" | "signatureLocateMethods">,
): string[] {
  if (!pdf.hasSignature) return [];
  const methods = pdf.signatureLocateMethods ?? [];
  if (methods.length === 0) return ["有签章"];
  return [...new Set(methods)].map((method) => getLocateMethodMeta(method).shortLabel);
}
