import type { Viewport } from "@/lib/pdfjs";
import type { Field, StreamHighlight } from "../api";

export interface PageMarker {
  name: string;
  kind?: Field["kind"];
  pageIndex?: number;
  rect: readonly number[];
}

export interface RulerTick {
  value: number;
  pixel: number;
  major: boolean;
  label: string;
}

export const GUIDE_GUTTER = 30;
export const GUIDE_BAND = 20;

export interface PdfPointerPoint {
  x: number;
  y: number;
  px: number;
  py: number;
}

export function clientPointToPdf(
  clientX: number,
  clientY: number,
  bounds: DOMRect,
  view: Viewport,
  options: { clamp?: boolean; requireInside?: boolean } = {},
): PdfPointerPoint | undefined {
  if (!bounds.width || !bounds.height) return undefined;
  const px = ((clientX - bounds.left) * view.width) / bounds.width;
  const py = ((clientY - bounds.top) * view.height) / bounds.height;
  if (options.requireInside && (px < 0 || py < 0 || px > view.width || py > view.height)) {
    return undefined;
  }
  const [rawX, rawY] = view.convertToPdfPoint(px, py);
  if (
    rawX === undefined ||
    rawY === undefined ||
    !Number.isFinite(rawX) ||
    !Number.isFinite(rawY)
  ) {
    return undefined;
  }
  if (!options.clamp) {
    return { x: rawX, y: rawY, px, py };
  }
  const [minX, minY, maxX, maxY] = view.viewBox;
  return {
    x: Math.min(maxX, Math.max(minX, rawX)),
    y: Math.min(maxY, Math.max(minY, rawY)),
    px,
    py,
  };
}

export function rectangleStyle(view: Viewport, rect: readonly number[], minSize = 0) {
  const [x1 = 0, y1 = 0, x2 = 0, y2 = 0] = rect;
  const [left = 0, top = 0] = view.convertToViewportPoint(x1, y1);
  const [right = 0, bottom = 0] = view.convertToViewportPoint(x2, y2);
  return {
    left: `${Math.min(left, right)}px`,
    top: `${Math.min(top, bottom)}px`,
    width: `${Math.max(minSize, Math.abs(right - left))}px`,
    height: `${Math.max(minSize, Math.abs(bottom - top))}px`,
  };
}

// 页面旋转后屏幕水平/垂直方向对应的 PDF 轴会互换，先按实际变换结果判定。
export function getHorizontalAxis(view: Viewport): "x" | "y" {
  const [minX = 0, minY = 0, maxX = 0, maxY = 0] = view.viewBox;
  const origin = view.convertToViewportPoint(minX, minY)[0] ?? 0;
  const alongX = view.convertToViewportPoint(maxX, minY)[0] ?? 0;
  const alongY = view.convertToViewportPoint(minX, maxY)[0] ?? 0;
  return Math.abs(alongX - origin) >= Math.abs(alongY - origin) ? "x" : "y";
}

function formatTick(value: number) {
  return Number.isInteger(value) ? String(value) : value.toFixed(1);
}

export function buildRulerTicks(view: Viewport, axis: "x" | "y", component: 0 | 1): RulerTick[] {
  const [minX = 0, minY = 0, maxX = 0, maxY = 0] = view.viewBox;
  const min = axis === "x" ? minX : minY;
  const max = axis === "x" ? maxX : maxY;
  const span = max - min;
  if (!Number.isFinite(span) || span <= 0) return [];
  const perUnit = (component === 0 ? view.width : view.height) / span;
  if (!Number.isFinite(perUnit) || perUnit <= 0) return [];

  const steps = [1, 2, 5, 10, 20, 25, 50, 100, 200, 500, 1000];
  const major = steps.find((step) => step * perUnit >= 64) ?? 1000;
  const minor = [major / 5, major / 2].find((step) => step * perUnit >= 6) ?? major;

  const ticks: RulerTick[] = [];
  const start = Math.ceil(min / minor - 1e-9) * minor;
  for (let value = start; value <= max + 1e-6 && ticks.length < 2000; value += minor) {
    const point =
      axis === "x"
        ? view.convertToViewportPoint(value, minY)
        : view.convertToViewportPoint(minX, value);
    const pixel = point[component];
    if (!Number.isFinite(pixel)) continue;
    const ratio = value / major;
    ticks.push({
      value,
      pixel,
      major: Math.abs(ratio - Math.round(ratio)) < 1e-6,
      label: formatTick(Number(value.toFixed(3))),
    });
  }
  return ticks;
}

export function streamEventTone(kind: StreamHighlight["kind"]): "image" | "line" | "text" {
  if (kind === "TEXT") return "text";
  if (kind === "LINE" || kind === "PATH") return "line";
  return "image";
}
