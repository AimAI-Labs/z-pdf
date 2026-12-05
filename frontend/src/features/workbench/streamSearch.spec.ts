import { describe, expect, it } from "vite-plus/test";
import type { StreamPage } from "./api";
import {
  findKeywordMatches,
  findSplitKeywordPages,
  formatBaselinePosition,
  hasEdgeWhitespace,
  hitTestStreamEvent,
  splitHighlightSegments,
} from "./streamSearch";

const samplePages: StreamPage[] = [
  {
    pageNumber: 1,
    width: 595,
    height: 842,
    events: [
      {
        index: 0,
        type: "TEXT",
        text: "  甲方（盖章） ",
        baseline: { x: 72, y: 148.5, width: 84, height: 0 },
        rect: [72, 145, 156, 158],
        fontName: "SimSun",
        fontSize: 12,
      },
      {
        index: 1,
        type: "IMAGE",
        resourceName: "Im0",
        inline: false,
        baseline: null,
        rect: [400, 100, 520, 220],
        pixelWidth: 300,
        pixelHeight: 300,
      },
      {
        index: 2,
        type: "TEXT",
        text: "alpha beta",
        baseline: { x: 72, y: 120, width: 55, height: 0 },
        rect: [72, 118, 127, 130],
        fontName: "Helvetica",
        fontSize: 10,
      },
      {
        index: 3,
        type: "LINE",
        baseline: null,
        rect: [72, 118, 200, 118],
        segments: [[72, 118, 200, 118]],
        closed: false,
        stroke: true,
        fill: false,
        lineWidth: 0.5,
        segmentsTruncated: false,
      },
    ],
    contentStream: "BT /F1 12 Tf ET",
    contentStreamByteLength: 15,
    contentStreamTruncated: false,
  },
  {
    pageNumber: 2,
    width: 595,
    height: 842,
    events: [
      {
        index: 0,
        type: "TEXT",
        text: "乙方（",
        baseline: { x: 80, y: 200, width: 30, height: 0 },
        rect: [80, 198, 110, 210],
        fontName: "SimSun",
        fontSize: 12,
      },
      {
        index: 1,
        type: "TEXT",
        text: "盖章）",
        baseline: { x: 110, y: 200, width: 36, height: 0 },
        rect: [110, 198, 146, 210],
        fontName: "SimSun",
        fontSize: 12,
      },
    ],
    contentStream: "BT /F1 12 Tf ET",
    contentStreamByteLength: 15,
    contentStreamTruncated: false,
  },
];

describe("streamSearch", () => {
  it("returns empty results for empty keyword", () => {
    expect(findKeywordMatches(samplePages, "")).toEqual([]);
    expect(findSplitKeywordPages(samplePages, "")).toEqual([]);
  });

  it("matches exact case-sensitive and space-sensitive substrings across pages", () => {
    const matches = findKeywordMatches(samplePages, "盖章");
    expect(matches).toHaveLength(2);
    expect(matches[0]).toMatchObject({ pageNumber: 1, eventIndex: 0 });
    expect(matches[1]).toMatchObject({ pageNumber: 2, eventIndex: 1 });

    expect(findKeywordMatches(samplePages, "ALPHA")).toEqual([]);
    expect(findKeywordMatches(samplePages, "alpha  beta")).toEqual([]);
    expect(findKeywordMatches(samplePages, "alpha beta")).toHaveLength(1);
  });

  it("diagnoses pages where keyword is split across consecutive text fragments", () => {
    expect(findKeywordMatches(samplePages, "乙方（盖章）")).toEqual([]);
    expect(findSplitKeywordPages(samplePages, "乙方（盖章）")).toEqual([2]);

    // When direct matches already exist, split diagnosis returns empty.
    expect(findSplitKeywordPages(samplePages, "盖章")).toEqual([]);
    // Single character cannot be split across chunks.
    expect(findSplitKeywordPages(samplePages, "丙")).toEqual([]);
  });

  it("splits text into plain and highlighted segments without HTML string concatenation", () => {
    expect(splitHighlightSegments("a<script>a", "a")).toEqual([
      { text: "a", matched: true },
      { text: "<script>", matched: false },
      { text: "a", matched: true },
    ]);
    expect(splitHighlightSegments("hello", "")).toEqual([{ text: "hello", matched: false }]);
  });

  it("prefers text over overlapping form lines and still hits standalone lines", () => {
    const events = samplePages[0].events;
    expect(hitTestStreamEvent(events, 80, 118)?.type).toBe("TEXT");
    expect(hitTestStreamEvent(events, 180, 118)?.type).toBe("LINE");
  });

  it("detects edge or blank whitespace and formats baseline position summary", () => {
    expect(hasEdgeWhitespace("  甲方（盖章） ")).toBe(true);
    expect(hasEdgeWhitespace("   ")).toBe(true);
    expect(hasEdgeWhitespace("甲方")).toBe(false);

    const first = findKeywordMatches(samplePages, "甲方（盖章）")[0];
    expect(first).toBeDefined();
    expect(formatBaselinePosition(first!)).toBe(
      "x=72.00, y=148.50, width=84.00, height=0.00, page=1",
    );
  });
});
