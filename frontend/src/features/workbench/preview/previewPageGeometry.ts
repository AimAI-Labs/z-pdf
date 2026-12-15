import type { Viewport } from "@/lib/pdfjs";
import { GUIDE_GUTTER } from "./pdfCoords";

export const DEFAULT_PAGE_ASPECT_RATIO = 1.414;
const MAX_PAGE_DIMENSION = 16000;

export function pageContentWidth(availableWidth: number, showGuides: boolean): number {
  return availableWidth - (showGuides ? GUIDE_GUTTER * 2 : 0);
}

export function fitPreviewPage(
  contentWidth: number,
  zoom: number,
  aspectRatio = DEFAULT_PAGE_ASPECT_RATIO,
) {
  const width = Math.min(contentWidth * zoom, MAX_PAGE_DIMENSION / Math.max(1, aspectRatio));
  return { width, height: width * aspectRatio };
}

export function previewViewportScale(
  viewport: Pick<Viewport, "width" | "height" | "scale">,
  contentWidth: number,
  zoom: number,
): number {
  const { width } = fitPreviewPage(contentWidth, zoom, viewport.height / viewport.width);
  return (width / viewport.width) * viewport.scale;
}
