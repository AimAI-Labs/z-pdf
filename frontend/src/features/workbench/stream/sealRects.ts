export interface SealRectLike {
  pageIndex: number;
  rect: readonly number[];
}

// 定位对象与章位区域的重合度阈值：面积接近同一区域时才认定该对象就是签章。
const MIN_OVERLAP_RATIO = 0.6;

function area(rect: readonly number[]): number {
  const [x1 = 0, y1 = 0, x2 = 0, y2 = 0] = rect;
  return Math.abs((x2 - x1) * (y2 - y1));
}

function intersectionArea(a: readonly number[], b: readonly number[]): number {
  const [ax1 = 0, ay1 = 0, ax2 = 0, ay2 = 0] = a;
  const [bx1 = 0, by1 = 0, bx2 = 0, by2 = 0] = b;
  const left = Math.max(Math.min(ax1, ax2), Math.min(bx1, bx2));
  const right = Math.min(Math.max(ax1, ax2), Math.max(bx1, bx2));
  const bottom = Math.max(Math.min(ay1, ay2), Math.min(by1, by2));
  const top = Math.min(Math.max(ay1, ay2), Math.max(by1, by2));
  if (right <= left || top <= bottom) return 0;
  return (right - left) * (top - bottom);
}

/** 判断数据流定位到的对象区域是否就是某个签章区域（按同页 IoU 比对，避免整页级别的对象被误判）。 */
export function isSealRect(
  regions: readonly SealRectLike[],
  pageNumber: number,
  rect: readonly number[],
): boolean {
  const targetArea = area(rect);
  if (!targetArea) return false;
  return regions.some((region) => {
    if (region.pageIndex !== pageNumber - 1) return false;
    const regionArea = area(region.rect);
    if (!regionArea) return false;
    const overlap = intersectionArea(rect, region.rect);
    if (!overlap) return false;
    const union = targetArea + regionArea - overlap;
    return union > 0 && overlap / union >= MIN_OVERLAP_RATIO;
  });
}
