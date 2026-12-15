import { describe, expect, it } from "vite-plus/test";
import {
  MAX_ZOOM,
  MIN_ZOOM,
  ZOOM_PRESETS,
  clampZoom,
  formatZoomLabel,
  normalizeWheelDeltaY,
  sliderPositionToZoom,
  stepZoom,
  zoomToSliderPosition,
} from "./previewZoom";

describe("previewZoom", () => {
  it("clamps zoom values within supported bounds", () => {
    expect(clampZoom(0.1)).toBe(MIN_ZOOM);
    expect(clampZoom(1)).toBe(1);
    expect(clampZoom(20)).toBe(MAX_ZOOM);
    expect(MAX_ZOOM).toBe(10);
  });

  it("steps zoom in and out without floating-point drift", () => {
    expect(stepZoom(1, 1)).toBe(1.25);
    expect(stepZoom(1, -1)).toBe(0.75);
    expect(stepZoom(4, 1)).toBe(5);
    expect(stepZoom(4.3, 1)).toBe(5);
    expect(stepZoom(4.3, -1)).toBe(4);
    expect(stepZoom(8, 1)).toBe(10);
    expect(stepZoom(10, -1)).toBe(8);
    expect(stepZoom(8, -1)).toBe(6);
    expect(stepZoom(MIN_ZOOM, -1)).toBe(MIN_ZOOM);
    expect(stepZoom(MAX_ZOOM, 1)).toBe(MAX_ZOOM);
  });

  it("maps the slider logarithmically across the full zoom range", () => {
    expect(zoomToSliderPosition(MIN_ZOOM)).toBe(0);
    expect(zoomToSliderPosition(MAX_ZOOM)).toBe(100);
    expect(sliderPositionToZoom(0)).toBe(MIN_ZOOM);
    expect(sliderPositionToZoom(100)).toBe(MAX_ZOOM);
    for (const zoom of [0.5, 1, 2, 4, MAX_ZOOM]) {
      expect(sliderPositionToZoom(zoomToSliderPosition(zoom))).toBe(zoom);
    }
    expect(zoomToSliderPosition(2)).toBeGreaterThan(zoomToSliderPosition(1));
    expect(zoomToSliderPosition(4)).toBeGreaterThan(zoomToSliderPosition(2));
  });

  it("keeps preset options within the supported zoom range", () => {
    expect(ZOOM_PRESETS[0]).toBe(MIN_ZOOM);
    expect(ZOOM_PRESETS[ZOOM_PRESETS.length - 1]).toBe(MAX_ZOOM);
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
    expect(formatZoomLabel(8)).toBe("800%");
    expect(formatZoomLabel(10)).toBe("1000%");
  });
});
