import type { PdfTextItem } from "@/lib/pdfjs";
import type { PdfRect2D } from "../types";

/** 页面上可编辑的一段连续文本；由同一行的多个 PDF.js 文本项合并而来。 */
export interface TextBlock {
  key: string;
  pageIndex: number;
  text: string;
  /** 原始文本项各自的包围盒，作为后端定位并删除原绘制指令的依据。 */
  rects: PdfRect2D[];
  bbox: PdfRect2D;
  baselineX: number;
  baselineY: number;
  fontSize: number;
}

interface Fragment {
  text: string;
  rect: PdfRect2D;
  baselineX: number;
  baselineY: number;
  fontSize: number;
}

const MAX_BLOCKS_PER_PAGE = 1200;
const MAX_ITEMS_PER_PAGE = 4000;

function mergeRects(rects: readonly PdfRect2D[]): PdfRect2D {
  const first = rects[0] ?? { x1: 0, y1: 0, x2: 0, y2: 0 };
  let x1 = first.x1;
  let y1 = first.y1;
  let x2 = first.x2;
  let y2 = first.y2;
  for (const rect of rects) {
    x1 = Math.min(x1, rect.x1);
    y1 = Math.min(y1, rect.y1);
    x2 = Math.max(x2, rect.x2);
    y2 = Math.max(y2, rect.y2);
  }
  return { x1, y1, x2, y2 };
}

/**
 * 把 PDF.js 文本项换算成 PDF 用户空间片段。
 *
 * <p>PDF.js v6 的 textContent 中 transform 的平移分量已经是页面用户空间坐标（y 轴向上），
 * 与后端内容流的坐标一致，因此不能再套一层 viewport 反算，否则会得到上下翻转的位置。
 */
function toFragment(item: PdfTextItem): Fragment | undefined {
  const text = (item.str ?? "").replace(/\s+$/, "");
  if (!text.trim()) return undefined;
  const transform = item.transform;
  if (!transform || transform.length !== 6) return undefined;
  const baselineX = transform[4];
  const baselineY = transform[5];
  const width = item.width ?? 0;
  const height = item.height ?? 0;
  if (!Number.isFinite(baselineX) || !Number.isFinite(baselineY)) return undefined;
  if (!(width > 0.01) || !(height > 0.01)) return undefined;

  const left = Math.min(baselineX, baselineX + width);
  const right = Math.max(baselineX, baselineX + width);
  return {
    text,
    rect: {
      x1: left,
      // 基线以上取 ascent 近似，基线以下只需覆盖极少下伸部分。
      y1: baselineY - height * 0.24,
      x2: right,
      y2: baselineY + height * 0.86,
    },
    baselineX,
    baselineY,
    fontSize: height,
  };
}

/**
 * 按行聚合文本项。中文 PDF 常按单字输出文本项，逐项编辑没有意义，
 * 因此同一基线上水平相邻的片段会合并为一个可编辑块。
 */
export function extractTextBlocks(pageIndex: number, items: readonly PdfTextItem[]): TextBlock[] {
  const fragments: Fragment[] = [];
  for (const item of items.slice(0, MAX_ITEMS_PER_PAGE)) {
    const fragment = toFragment(item);
    if (fragment) fragments.push(fragment);
  }
  if (fragments.length === 0) return [];

  // PDF 用户空间 y 轴向上：按 y 降序即从上到下。
  const rows: Fragment[][] = [];
  const ordered = [...fragments].sort(
    (left, right) => right.baselineY - left.baselineY || left.baselineX - right.baselineX,
  );
  for (const fragment of ordered) {
    const row = rows.at(-1);
    const anchor = row?.[0];
    if (
      row &&
      anchor &&
      Math.abs(anchor.baselineY - fragment.baselineY) <= Math.max(1.5, anchor.fontSize * 0.45)
    ) {
      row.push(fragment);
    } else {
      rows.push([fragment]);
    }
  }

  const blocks: TextBlock[] = [];
  for (const row of rows) {
    row.sort((left, right) => left.baselineX - right.baselineX);
    let current: Fragment[] = [];
    const flush = () => {
      if (current.length === 0) return;
      const rects = current.map((fragment) => fragment.rect);
      let text = "";
      let fontSize = 0;
      for (let index = 0; index < current.length; index++) {
        const fragment = current[index];
        const previous = index > 0 ? current[index - 1] : undefined;
        if (previous && fragment.rect.x1 - previous.rect.x2 > previous.fontSize * 0.22) {
          text += " ";
        }
        text += fragment.text;
        fontSize = Math.max(fontSize, fragment.fontSize);
      }
      const first = current[0];
      blocks.push({
        key: `${pageIndex}:${blocks.length}`,
        pageIndex,
        text,
        rects,
        bbox: mergeRects(rects),
        baselineX: first.baselineX,
        baselineY: first.baselineY,
        fontSize,
      });
      current = [];
    };
    for (const fragment of row) {
      const previous = current.at(-1);
      if (
        current.length >= 64 ||
        (previous && fragment.rect.x1 - previous.rect.x2 > Math.max(2, previous.fontSize * 1.6))
      ) {
        flush();
      }
      current.push(fragment);
    }
    flush();
    if (blocks.length >= MAX_BLOCKS_PER_PAGE) break;
  }
  return blocks.slice(0, MAX_BLOCKS_PER_PAGE);
}
