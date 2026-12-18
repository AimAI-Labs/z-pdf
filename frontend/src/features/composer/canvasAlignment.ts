import { clamp, snapValue } from "./controlFactory";
import type { CanvasControl, CanvasPage } from "./types";

const GUIDE_DISTANCE_PX = 5;

export function alignControl(
  control: Pick<CanvasControl, "x" | "y" | "width" | "height">,
  page: Pick<CanvasPage, "width" | "height" | "items">,
  zoom: number,
  snapToGrid: boolean,
  bypass: boolean,
  movingId?: string,
) {
  const tolerance = GUIDE_DISTANCE_PX / zoom;

  function alignAxis(axis: "x" | "y", dimension: "width" | "height") {
    const size = control[dimension];
    const limit = Math.max(0, page[dimension] - size);
    const start = clamp(control[axis], 0, limit);
    // 画布内移动按左上角吸附网格，控件库拖入按鼠标所在的中心点吸附。
    const offset = movingId === undefined ? size / 2 : 0;
    const grid = snapValue(start + offset, snapToGrid && !bypass) - offset;
    let position = clamp(grid, 0, limit);
    let guide: number | undefined;
    let nearest = Infinity;

    function consider(line: number, anchor: number) {
      const candidate = line - anchor;
      const distance = Math.abs(candidate - start);
      if (candidate < 0 || candidate > limit || distance > tolerance || distance >= nearest) return;
      position = candidate;
      guide = line;
      nearest = distance;
    }

    if (!bypass) {
      consider(0, 0);
      consider(page[dimension] / 2, size / 2);
      consider(page[dimension], size);
      for (const item of page.items) {
        if (item.instanceId === movingId) continue;
        const first = item[axis];
        const last = first + item[dimension];
        consider(first, 0);
        consider(last, size);
        consider((first + last) / 2, size / 2);
        consider(first, size);
        consider(last, 0);
      }
    }
    return { position, guide };
  }

  const horizontal = alignAxis("x", "width");
  const vertical = alignAxis("y", "height");
  return {
    x: horizontal.position,
    y: vertical.position,
    width: control.width,
    height: control.height,
    guideX: horizontal.guide,
    guideY: vertical.guide,
  };
}
