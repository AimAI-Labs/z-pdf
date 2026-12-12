import type { PdfTextItem } from "@/lib/pdfjs";
import type { PdfRect2D } from "../types";

/** 页面上可编辑的一段连续文本；由同一基线方向的多个 PDF.js 文本项合并而来。 */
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
  /** 文本基线逆时针旋转角度（度，范围 -180..180；近似 0° 归一化为 0）。 */
  rotation: number;
}

interface Fragment {
  text: string;
  rect: PdfRect2D;
  baselineX: number;
  baselineY: number;
  fontSize: number;
  rotation: number;
  ux: number;
  uy: number;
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
  const [a = 0, b = 0, c = 0, d = 0, baselineX = 0, baselineY = 0] = transform;
  const width = item.width ?? 0;
  const scaleX = Math.hypot(a, b);
  const scaleY = Math.hypot(c, d);
  const height = item.height && item.height > 0.01 ? item.height : scaleY;
  if (!Number.isFinite(baselineX) || !Number.isFinite(baselineY)) return undefined;
  if (!(width > 0.01) || !(height > 0.01)) return undefined;

  let rotation = (Math.atan2(b, a) * 180) / Math.PI;
  if (Math.abs(rotation) < 0.5) rotation = 0;
  else if (rotation <= -179.5) rotation = 180;

  const ux = rotation === 0 ? 1 : scaleX > 1e-6 ? a / scaleX : Math.cos((rotation * Math.PI) / 180);
  const uy = rotation === 0 ? 0 : scaleX > 1e-6 ? b / scaleX : Math.sin((rotation * Math.PI) / 180);
  const vx = -uy;
  const vy = ux;

  const desc = height * 0.24;
  const asc = height * 0.86;
  const p0x = baselineX - vx * desc;
  const p0y = baselineY - vy * desc;
  const p1x = baselineX + ux * width - vx * desc;
  const p1y = baselineY + uy * width - vy * desc;
  const p2x = baselineX + vx * asc;
  const p2y = baselineY + vy * asc;
  const p3x = baselineX + ux * width + vx * asc;
  const p3y = baselineY + uy * width + vy * asc;

  return {
    text,
    rect: {
      x1: Math.min(p0x, p1x, p2x, p3x),
      y1: Math.min(p0y, p1y, p2y, p3y),
      x2: Math.max(p0x, p1x, p2x, p3x),
      y2: Math.max(p0y, p1y, p2y, p3y),
    },
    baselineX,
    baselineY,
    fontSize: height,
    rotation,
    ux,
    uy,
  };
}

function flushSequence(
  pageIndex: number,
  current: readonly Fragment[],
  blocks: TextBlock[],
  projection: (fragment: Fragment) => { start: number; end: number },
) {
  if (current.length === 0) return;
  const rects = current.map((fragment) => fragment.rect);
  let text = "";
  let fontSize = 0;
  for (let index = 0; index < current.length; index++) {
    const fragment = current[index];
    const previous = index > 0 ? current[index - 1] : undefined;
    if (previous) {
      const gap = projection(fragment).start - projection(previous).end;
      if (gap > previous.fontSize * 0.22) text += " ";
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
    rotation: first.rotation,
  });
}

function appendRowFragments(
  pageIndex: number,
  orderedRow: readonly Fragment[],
  blocks: TextBlock[],
  projection: (fragment: Fragment) => { start: number; end: number },
) {
  let current: Fragment[] = [];
  for (const fragment of orderedRow) {
    const previous = current.at(-1);
    if (
      current.length >= 64 ||
      (previous &&
        projection(fragment).start - projection(previous).end >
          Math.max(2, previous.fontSize * 1.6))
    ) {
      flushSequence(pageIndex, current, blocks, projection);
      current = [];
      if (blocks.length >= MAX_BLOCKS_PER_PAGE) return;
    }
    current.push(fragment);
  }
  flushSequence(pageIndex, current, blocks, projection);
}

/**
 * 按行聚合文本项。中文 PDF 常按单字输出文本项，逐项编辑没有意义，
 * 因此同一基线上水平（或同角度旋转）相邻的片段会合并为一个可编辑块。
 */
export function extractTextBlocks(pageIndex: number, items: readonly PdfTextItem[]): TextBlock[] {
  const horizontal: Fragment[] = [];
  const rotated: Fragment[] = [];
  for (const item of items.slice(0, MAX_ITEMS_PER_PAGE)) {
    const fragment = toFragment(item);
    if (!fragment) continue;
    if (fragment.rotation === 0) horizontal.push(fragment);
    else rotated.push(fragment);
  }
  if (horizontal.length === 0 && rotated.length === 0) return [];

  const blocks: TextBlock[] = [];

  if (horizontal.length > 0) {
    // PDF 用户空间 y 轴向上：按 y 降序即从上到下。
    const rows: Fragment[][] = [];
    const ordered = [...horizontal].sort(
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
    const horizProj = (fragment: Fragment) => ({
      start: fragment.rect.x1,
      end: fragment.rect.x2,
    });
    for (const row of rows) {
      row.sort((left, right) => left.baselineX - right.baselineX);
      appendRowFragments(pageIndex, row, blocks, horizProj);
      if (blocks.length >= MAX_BLOCKS_PER_PAGE) break;
    }
  }

  if (rotated.length > 0 && blocks.length < MAX_BLOCKS_PER_PAGE) {
    const groups: Fragment[][] = [];
    for (const fragment of rotated) {
      let target: Fragment[] | undefined;
      for (const group of groups) {
        const anchor = group[0];
        if (Math.abs(anchor.rotation - fragment.rotation) > 2) continue;
        const normalDist = Math.abs(
          (fragment.baselineX - anchor.baselineX) * -anchor.uy +
            (fragment.baselineY - anchor.baselineY) * anchor.ux,
        );
        if (normalDist <= Math.max(1.5, anchor.fontSize * 0.45)) {
          target = group;
          break;
        }
      }
      if (target) target.push(fragment);
      else groups.push([fragment]);
    }
    for (const group of groups) {
      const { ux, uy } = group[0];
      const proj = (fragment: Fragment) => {
        const origin = fragment.baselineX * ux + fragment.baselineY * uy;
        const span =
          Math.abs(ux) >= Math.abs(uy)
            ? fragment.rect.x2 - fragment.rect.x1
            : fragment.rect.y2 - fragment.rect.y1;
        return { start: origin, end: origin + span };
      };
      group.sort((left, right) => proj(left).start - proj(right).start);
      appendRowFragments(pageIndex, group, blocks, proj);
      if (blocks.length >= MAX_BLOCKS_PER_PAGE) break;
    }
  }

  return blocks.slice(0, MAX_BLOCKS_PER_PAGE);
}
