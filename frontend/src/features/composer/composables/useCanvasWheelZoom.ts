import { nextTick, type Ref } from "vue";
import {
  normalizeWheelDeltaY,
  WHEEL_ZOOM_THRESHOLD,
  ZOOM_PRESETS,
} from "../../workbench/previewZoom";

export function useCanvasWheelZoom(
  stageRef: Readonly<Ref<HTMLElement | null>>,
  sheetRef: Readonly<Ref<HTMLElement | null>>,
  zoom: Readonly<Ref<number>>,
  onZoom: (next: number) => void,
) {
  let wheelDelta = 0;

  return async function handleWheel(event: WheelEvent) {
    if (!event.ctrlKey && !event.metaKey) return;
    event.preventDefault();
    const stage = stageRef.value;
    const sheet = sheetRef.value;
    if (!stage || !sheet || !event.deltaY) return;

    const delta = normalizeWheelDeltaY(event.deltaY, event.deltaMode);
    if (Math.sign(wheelDelta) !== Math.sign(delta)) wheelDelta = 0;
    wheelDelta += delta;
    if (Math.abs(wheelDelta) < WHEEL_ZOOM_THRESHOLD) return;
    const current = zoom.value;
    const next =
      wheelDelta < 0
        ? ZOOM_PRESETS.find((level) => level > current)
        : [...ZOOM_PRESETS].reverse().find((level) => level < current);
    wheelDelta = 0;
    if (!next) return;

    // Keep the same PDF point under the pointer even when the sheet recenters.
    const before = sheet.getBoundingClientRect();
    if (!before.width || !before.height) return;
    const x = (event.clientX - before.left) / before.width;
    const y = (event.clientY - before.top) / before.height;
    onZoom(next);
    await nextTick();
    const after = sheet.getBoundingClientRect();
    stage.scrollLeft += after.left + x * after.width - event.clientX;
    stage.scrollTop += after.top + y * after.height - event.clientY;
  };
}
