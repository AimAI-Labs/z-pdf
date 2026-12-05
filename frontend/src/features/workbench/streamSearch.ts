import type { StreamEvent, StreamPage, StreamTextEvent } from "./api";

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

/**
 * 诊断关键字被拆分到多个 TEXT 片段的页面。
 *
 * `hasDirectMatches` 允许调用方传入已知的直接命中结果，避免重复全量遍历。
 */
export function findSplitKeywordPages(
  pages: readonly StreamPage[],
  keyword: string,
  hasDirectMatches?: boolean,
): number[] {
  if (keyword.length <= 1) return [];
  if (hasDirectMatches ?? findKeywordMatches(pages, keyword).length > 0) return [];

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

/**
 * 根据 PDF 坐标系下的点击/悬停位置，命中当前页最贴合的渲染事件。
 * 优先级：严格命中优先于容差命中 -> TEXT 优先于 LINE 优先于 IMAGE -> 包围盒面积更小 -> 后绘制（index 更大）。
 */
export function hitTestStreamEvent(
  events: readonly StreamEvent[],
  x: number,
  y: number,
  tolerance = 2,
): StreamEvent | undefined {
  if (!Number.isFinite(x) || !Number.isFinite(y) || events.length === 0) return undefined;

  let best:
    | { event: StreamEvent; exact: boolean; priority: number; area: number; index: number }
    | undefined;

  for (const event of events) {
    if (!event.rect) continue;
    const [x1, y1, x2, y2] = event.rect;
    const minX = Math.min(x1, x2);
    const maxX = Math.max(x1, x2);
    const minY = Math.min(y1, y2);
    const maxY = Math.max(y1, y2);

    if (
      x < minX - tolerance ||
      x > maxX + tolerance ||
      y < minY - tolerance ||
      y > maxY + tolerance
    ) {
      continue;
    }

    const exact = x >= minX && x <= maxX && y >= minY && y <= maxY;
    const area = Math.max(0, maxX - minX) * Math.max(0, maxY - minY);
    const candidate = {
      event,
      exact,
      priority: eventPriority(event.type),
      area,
      index: event.index,
    };

    if (!best || isBetterHit(candidate, best)) {
      best = candidate;
    }
  }

  return best?.event;
}

function eventPriority(type: StreamEvent["type"]): number {
  if (type === "TEXT") return 0;
  if (type === "LINE") return 1;
  if (type === "PATH" || type === "IMAGE" || type === "WIDGET" || type === "ANNOTATION") return 2;
  return 3;
}

function isBetterHit(
  a: { exact: boolean; priority: number; area: number; index: number },
  b: { exact: boolean; priority: number; area: number; index: number },
): boolean {
  if (a.exact !== b.exact) return a.exact;
  if (a.priority !== b.priority) return a.priority < b.priority;
  if (Math.abs(a.area - b.area) > 1e-3) return a.area < b.area;
  return a.index > b.index;
}
