import type { StreamPage, StreamTextEvent } from "./api";

export interface KeywordMatch {
  key: string;
  pageNumber: number;
  eventIndex: number;
  event: StreamTextEvent;
}

export interface TextSegment {
  text: string;
  matched: boolean;
}

export function streamEventKey(pageNumber: number, eventIndex: number): string {
  return `${pageNumber}:${eventIndex}`;
}

export function findKeywordMatches(pages: readonly StreamPage[], keyword: string): KeywordMatch[] {
  if (!keyword) return [];
  const matches: KeywordMatch[] = [];
  for (const page of pages) {
    for (const event of page.events) {
      if (event.type === "TEXT" && event.text.includes(keyword)) {
        matches.push({
          key: streamEventKey(page.pageNumber, event.index),
          pageNumber: page.pageNumber,
          eventIndex: event.index,
          event,
        });
      }
    }
  }
  return matches;
}

export function findSplitKeywordPages(pages: readonly StreamPage[], keyword: string): number[] {
  if (keyword.length <= 1) return [];
  if (findKeywordMatches(pages, keyword).length > 0) return [];

  const splitPages: number[] = [];
  for (const page of pages) {
    const joined = page.events
      .filter((event): event is StreamTextEvent => event.type === "TEXT")
      .map((event) => event.text)
      .join("");
    if (joined.includes(keyword)) {
      splitPages.push(page.pageNumber);
    }
  }
  return splitPages;
}

export function splitHighlightSegments(text: string, keyword: string): TextSegment[] {
  if (!keyword) {
    return [{ text, matched: false }];
  }
  const segments: TextSegment[] = [];
  let cursor = 0;
  let found = text.indexOf(keyword, cursor);
  while (found !== -1) {
    if (found > cursor) {
      segments.push({ text: text.slice(cursor, found), matched: false });
    }
    segments.push({ text: keyword, matched: true });
    cursor = found + keyword.length;
    found = text.indexOf(keyword, cursor);
  }
  if (cursor < text.length || segments.length === 0) {
    segments.push({ text: text.slice(cursor), matched: false });
  }
  return segments;
}

export function hasEdgeWhitespace(text: string): boolean {
  return text.length > 0 && (text.trim().length === 0 || text !== text.trim());
}

export function formatBaselinePosition(match: KeywordMatch): string {
  const { x, y, width, height } = match.event.baseline;
  return `x=${x.toFixed(2)}, y=${y.toFixed(2)}, width=${width.toFixed(2)}, height=${height.toFixed(2)}, page=${match.pageNumber}`;
}
