import { describe, expect, it } from "vite-plus/test";
import { fitPreviewPage, pageContentWidth, previewViewportScale } from "./previewPageGeometry";

describe("preview page geometry", () => {
  it("uses the same fitted size for a placeholder and viewports at different scales", () => {
    const width = pageContentWidth(1200, true);
    const placeholder = fitPreviewPage(width, 1.25, 1.5);
    const base = { width: 600, height: 900, scale: 1 };
    const rendered = { width: 1200, height: 1800, scale: 2 };

    expect(placeholder).toEqual({ width: 1425, height: 2137.5 });
    expect(previewViewportScale(base, width, 1.25)).toBeCloseTo(placeholder.width / base.width);
    expect(previewViewportScale(rendered, width, 1.25)).toBeCloseTo(placeholder.width / base.width);
  });

  it("caps the longest edge when sizing the anchor page for the thumbnail rail", () => {
    const narrow = pageContentWidth(2800, false);
    const wide = pageContentWidth(3000, false);

    for (const aspectRatio of [0.75, 1.5]) {
      const narrowPage = fitPreviewPage(narrow, 10, aspectRatio);
      const widePage = fitPreviewPage(wide, 10, aspectRatio);

      expect(narrowPage).toEqual(widePage);
      expect(Math.max(widePage.width, widePage.height)).toBeCloseTo(20000);
    }
  });
});
