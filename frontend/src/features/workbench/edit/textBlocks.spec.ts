import { describe, expect, it } from "vite-plus/test";
import type { PdfTextItem } from "@/lib/pdfjs";
import { extractTextBlocks } from "./textBlocks";

function makeItem(str: string, x: number, y: number, width = 8, height = 12): PdfTextItem {
  return {
    str,
    transform: [height, 0, 0, height, x, y],
    width,
    height,
  };
}

describe("textBlocks", () => {
  it("merges adjacent single-character CJK fragments on the same baseline", () => {
    const blocks = extractTextBlocks(0, [
      makeItem("合", 72, 700, 12, 12),
      makeItem("同", 84, 700, 12, 12),
      makeItem("编", 96, 700, 12, 12),
      makeItem("号", 108, 700, 12, 12),
    ]);
    expect(blocks).toHaveLength(1);
    expect(blocks[0].text).toBe("合同编号");
    expect(blocks[0].rects).toHaveLength(4);
    expect(blocks[0].baselineX).toBe(72);
    expect(blocks[0].baselineY).toBe(700);
  });

  it("splits columns separated by a wide horizontal gap and keeps space for word gaps", () => {
    const blocks = extractTextBlocks(1, [
      makeItem("Hello", 72, 650, 30, 12),
      makeItem("World", 106, 650, 32, 12),
      makeItem("RightCol", 320, 650, 50, 12),
    ]);
    expect(blocks).toHaveLength(2);
    expect(blocks[0].text).toBe("Hello World");
    expect(blocks[1].text).toBe("RightCol");
  });

  it("splits long lines every 64 fragments to respect backend rect limits", () => {
    const items: PdfTextItem[] = [];
    for (let index = 0; index < 70; index++) {
      items.push(makeItem("字", 50 + index * 10, 500, 10, 10));
    }
    const blocks = extractTextBlocks(0, items);
    expect(blocks).toHaveLength(2);
    expect(blocks[0].rects).toHaveLength(64);
    expect(blocks[1].rects).toHaveLength(6);
  });

  it("filters out whitespace-only and invalid items", () => {
    const blocks = extractTextBlocks(0, [
      makeItem("   ", 72, 700, 10, 12),
      { str: "zero", transform: [12, 0, 0, 12, 72, 680], width: 0, height: 12 },
      makeItem("Valid", 72, 660, 30, 12),
    ]);
    expect(blocks).toHaveLength(1);
    expect(blocks[0].text).toBe("Valid");
    expect(blocks[0].rotation).toBe(0);
  });

  it("extracts 90-degree rotated text with bounding box and angle", () => {
    const blocks = extractTextBlocks(0, [
      { str: "竖排", transform: [0, 12, -12, 0, 200, 300], width: 24, height: 12 },
      { str: "文本", transform: [0, 12, -12, 0, 200, 326], width: 24, height: 12 },
    ]);
    expect(blocks).toHaveLength(1);
    expect(blocks[0].rotation).toBe(90);
    expect(blocks[0].text).toBe("竖排文本");
    expect(blocks[0].bbox.y2).toBeGreaterThan(340);
  });
});
