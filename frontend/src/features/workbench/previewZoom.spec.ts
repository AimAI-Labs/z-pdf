import { describe, expect, it } from "vite-plus/test";
import {
  MAX_ZOOM,
  MIN_ZOOM,
  clampZoom,
  formatZoomLabel,
  normalizeWheelDeltaY,
  stepZoom,
} from "./previewZoom";

describe("previewZoom", () => {
  it("clamps zoom values within supported bounds", () => {
    expect(clampZoom(0.1)).toBe(MIN_ZOOM);
    expect(clampZoom(1)).toBe(1);
    expect(clampZoom(10)).toBe(MAX_ZOOM);
  });

  it("steps zoom in and out without floating-point drift", () => {
    expect(stepZoom(1, 1)).toBe(1.25);
    expect(stepZoom(1, -1)).toBe(0.75);
    expect(stepZoom(MIN_ZOOM, -1)).toBe(MIN_ZOOM);
    expect(stepZoom(MAX_ZOOM, 1)).toBe(MAX_ZOOM);
  });

  it("normalizes wheel deltaY across pixel, line, and page modes", () => {
    expect(normalizeWheelDeltaY(-100, 0)).toBe(-100);
    expect(normalizeWheelDeltaY(-3, 1)).toBe(-48);
    expect(normalizeWheelDeltaY(1, 2)).toBe(100);
  });

  it("formats fit-width and percentage labels", () => {
    expect(formatZoomLabel(1)).toBe("适合宽度");
    expect(formatZoomLabel(0.75)).toBe("75%");
    expect(formatZoomLabel(1.75)).toBe("175%");
    expect(formatZoomLabel(4)).toBe("400%");
  });
});
