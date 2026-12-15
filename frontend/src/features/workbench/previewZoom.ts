const ZOOM_LEVELS = [
  0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 2.25, 2.5, 2.75, 3, 3.25, 3.5, 3.75, 4, 5, 6, 8, 10,
] as const;
export const ZOOM_PRESETS = [0.5, 0.75, 1, 1.25, 1.5, 2, 3, 4, 6, 8, 10] as const;
export const MIN_ZOOM = ZOOM_LEVELS[0];
export const MAX_ZOOM = ZOOM_LEVELS[ZOOM_LEVELS.length - 1];
const SLIDER_POSITION_MAX = 100;
export const WHEEL_ZOOM_THRESHOLD = 40;

export function clampZoom(value: number): number {
  const clamped = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, value));
  return Math.round(clamped * 100) / 100;
}

export function stepZoom(current: number, direction: 1 | -1): number {
  const zoom = clampZoom(current);
  if (direction === 1) {
    for (const level of ZOOM_LEVELS) {
      if (level > zoom + 1e-6) return level;
    }
    return MAX_ZOOM;
  }
  for (let index = ZOOM_LEVELS.length - 1; index >= 0; index -= 1) {
    const level = ZOOM_LEVELS[index]!;
    if (level < zoom - 1e-6) return level;
  }
  return MIN_ZOOM;
}

export function zoomToSliderPosition(zoom: number): number {
  const clamped = clampZoom(zoom);
  const position =
    (Math.log(clamped / MIN_ZOOM) / Math.log(MAX_ZOOM / MIN_ZOOM)) * SLIDER_POSITION_MAX;
  return Math.min(SLIDER_POSITION_MAX, Math.max(0, position));
}

export function sliderPositionToZoom(position: number): number {
  const clampedPosition = Math.min(SLIDER_POSITION_MAX, Math.max(0, position));
  const ratio = clampedPosition / SLIDER_POSITION_MAX;
  return clampZoom(MIN_ZOOM * (MAX_ZOOM / MIN_ZOOM) ** ratio);
}

export function normalizeWheelDeltaY(deltaY: number, deltaMode: number): number {
  if (deltaMode === 1) return deltaY * 16;
  if (deltaMode === 2) return deltaY * 100;
  return deltaY;
}

export function formatZoomLabel(zoom: number): string {
  return zoom === 1 ? "适合宽度" : `${Math.round(zoom * 100)}%`;
}
