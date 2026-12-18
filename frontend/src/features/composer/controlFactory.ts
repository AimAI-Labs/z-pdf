import { toRaw } from "vue";
import { createUuid } from "./idbStore";
import type { PresetControlDefinition } from "./presets";
import type {
  CanvasControl,
  CanvasPage,
  ControlKind,
  ParsedPdfControl,
  ParseMode,
  SavedControl,
} from "./types";

export const CONTROL_DRAG_MIME = "application/x-zpdf-control";
export const GRID_STEP = 8;
export const MIN_CONTROL_WIDTH = 20;
export const MIN_CONTROL_HEIGHT = 8;
const FONT_SIZE_RANGE = [6, 48] as const;
const LABEL_WIDTH_RANGE = [24, 240] as const;

export function clamp(value: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, value));
}

export function snapValue(value: number, snapToGrid: boolean): number {
  if (!snapToGrid) return Math.round(value * 10) / 10;
  return Math.round(value / GRID_STEP) * GRID_STEP;
}

export function labelText(item: CanvasControl): string {
  return typeof item.defaultValue === "string"
    ? item.defaultValue
    : item.label || item.placeholder || "文本标签";
}

export function normalizeControlFontSize(
  raw: number | undefined,
  kindOrFallback: ControlKind | number,
  height: number,
): number {
  const fallback =
    typeof kindOrFallback === "number" ? kindOrFallback : kindOrFallback === "LABEL" ? 12 : 10.5;
  if (typeof raw !== "number" || !Number.isFinite(raw) || raw <= 0) {
    return fallback;
  }
  const [minSize, maxSize] = FONT_SIZE_RANGE;
  if (raw > maxSize) {
    return clamp(Math.round(height * 0.65 * 10) / 10, minSize, maxSize);
  }
  return clamp(Math.round(raw * 10) / 10, minSize, maxSize);
}

export function clampControlNumericPatch(
  item: CanvasControl,
  field: "x" | "y" | "width" | "height" | "fontSize" | "maxLength" | "labelWidth",
  num: number,
  pageWidth: number,
  pageHeight: number,
): Partial<CanvasControl> {
  switch (field) {
    case "x":
      return { x: clamp(num, 0, Math.max(0, pageWidth - item.width)) };
    case "y":
      return { y: clamp(num, 0, Math.max(0, pageHeight - item.height)) };
    case "width":
      return {
        width: clamp(num, MIN_CONTROL_WIDTH, Math.max(MIN_CONTROL_WIDTH, pageWidth - item.x)),
      };
    case "height":
      return {
        height: clamp(num, MIN_CONTROL_HEIGHT, Math.max(MIN_CONTROL_HEIGHT, pageHeight - item.y)),
      };
    case "fontSize":
      return { fontSize: clamp(num, FONT_SIZE_RANGE[0], FONT_SIZE_RANGE[1]) };
    case "maxLength":
      return { maxLength: clamp(Math.round(num), 1, 4096) };
    case "labelWidth":
      return { labelWidth: clamp(num, LABEL_WIDTH_RANGE[0], LABEL_WIDTH_RANGE[1]) };
  }
}

function nextUniqueNameOnCanvas(pages: readonly CanvasPage[], baseName: string): string {
  const existing = new Set(pages.flatMap((p) => p.items.map((i) => i.name)));
  if (!existing.has(baseName)) return baseName;
  let seq = 2;
  while (existing.has(`${baseName}_${seq}`)) seq += 1;
  return `${baseName}_${seq}`;
}

function findNextPlacement(
  page: CanvasPage,
  width: number,
  height: number,
): { x: number; y: number } {
  const count = page.items.length;
  const colOffset = (count % 5) * 16;
  const rowOffset = count * 36;
  const x = clamp(36 + colOffset, 0, Math.max(0, page.width - width));
  const y = clamp(
    40 + (rowOffset % Math.max(120, page.height - height - 60)),
    0,
    Math.max(0, page.height - height),
  );
  return { x: Math.round(x), y: Math.round(y) };
}

export function controlGroup(item: Pick<SavedControl, "kind">): ParseMode {
  return item.kind === "TABLE_BLOCK" ? "TABLE_CELLS" : "AUTO";
}

export function parsedToSavedPayload(
  folderId: string,
  templateName: string,
  item: ParsedPdfControl,
): Omit<SavedControl, "id" | "createdAt" | "updatedAt"> {
  return {
    folderId,
    name: item.name,
    label: item.label,
    kind: item.kind,
    width: item.width,
    height: item.height,
    templateX: item.x,
    templateY: item.y,
    templatePage: item.pageNumber,
    defaultValue: item.defaultValue,
    required: item.required,
    readOnly: item.readOnly,
    maxLength: item.maxLength,
    fontSize: normalizeControlFontSize(item.fontSize, item.kind, item.height),
    bold: item.bold,
    align: item.align,
    labelPosition: item.labelPosition ?? "NONE",
    labelWidth: item.labelWidth,
    options: item.options ? item.options.map((o) => ({ ...o })) : undefined,
    radioDirection: item.radioDirection,
    placeholder: item.placeholder,
    borderWidth: item.borderWidth,
    blockTexts: item.blockTexts ? item.blockTexts.map((t) => ({ ...t })) : undefined,
    blockFields: item.blockFields ? item.blockFields.map((f) => ({ ...f })) : undefined,
    blockLines: item.blockLines ? item.blockLines.map((l) => ({ ...l })) : undefined,
    sourceTemplate: templateName,
  };
}

export function presetToSavedPayload(
  folderId: string,
  preset: PresetControlDefinition,
): Omit<SavedControl, "id" | "createdAt" | "updatedAt"> {
  return {
    folderId,
    name: preset.name,
    label: preset.label,
    kind: preset.kind,
    width: preset.width,
    height: preset.height,
    defaultValue: preset.defaultValue,
    required: preset.required,
    readOnly: preset.readOnly,
    maxLength: preset.maxLength,
    fontSize: preset.fontSize,
    bold: preset.bold,
    align: preset.align,
    labelPosition: preset.labelPosition,
    labelWidth: preset.labelWidth,
    options: preset.options?.map((o) => ({ ...o })),
    radioDirection: preset.radioDirection,
    placeholder: preset.placeholder,
    sourceTemplate: "预设控件库",
  };
}

export function canvasControlToSavedPayload(
  folderId: string,
  item: CanvasControl,
  pageNumber: number,
): Omit<SavedControl, "id" | "createdAt" | "updatedAt"> {
  return {
    folderId,
    name: item.name,
    label: item.label || item.name,
    kind: item.kind,
    width: item.width,
    height: item.height,
    templateX: item.x,
    templateY: item.y,
    templatePage: pageNumber,
    defaultValue: item.defaultValue,
    required: item.required,
    readOnly: item.readOnly,
    maxLength: item.maxLength,
    fontFamily: item.fontFamily,
    fontSize: item.fontSize,
    bold: item.bold,
    align: item.align,
    labelPosition: item.labelPosition,
    labelWidth: item.labelWidth,
    options: item.options?.map((o) => ({ ...o })),
    radioDirection: item.radioDirection,
    placeholder: item.placeholder,
    borderWidth: item.borderWidth,
    blockTexts: item.blockTexts?.map((t) => ({ ...t })),
    blockFields: item.blockFields?.map((f) => ({ ...f })),
    blockLines: item.blockLines?.map((l) => ({ ...l })),
    sourceTemplate: "画布自定义",
  };
}

// 旧模板和收藏可能带有自动生成的签章提示，保留其他自定义画布提示。
function savedPlaceholder({ kind, placeholder }: Pick<CanvasControl, "kind" | "placeholder">) {
  if (kind === "SIGNATURE" && (placeholder === "签章处" || placeholder === "申请人签字 / 盖章处")) {
    return undefined;
  }
  return placeholder;
}

export function createCanvasInstanceFromSaved(
  ctrl: SavedControl,
  page: CanvasPage,
  allPages: readonly CanvasPage[],
  opts?: { x?: number; y?: number; useTemplateCoords?: boolean },
): CanvasControl {
  const width = Math.min(ctrl.width, page.width);
  const height = Math.min(ctrl.height, page.height);
  let x: number;
  let y: number;
  if (opts?.x !== undefined && opts?.y !== undefined) {
    x = clamp(opts.x, 0, Math.max(0, page.width - width));
    y = clamp(opts.y, 0, Math.max(0, page.height - height));
  } else if (
    opts?.useTemplateCoords &&
    ctrl.templateX !== undefined &&
    ctrl.templateY !== undefined
  ) {
    x = clamp(ctrl.templateX, 0, Math.max(0, page.width - width));
    y = clamp(ctrl.templateY, 0, Math.max(0, page.height - height));
  } else {
    const pos = findNextPlacement(page, width, height);
    x = pos.x;
    y = pos.y;
  }

  return {
    instanceId: createUuid(),
    sourceId: ctrl.id,
    name: nextUniqueNameOnCanvas(allPages, ctrl.name),
    label: ctrl.label,
    kind: ctrl.kind,
    x,
    y,
    width,
    height,
    defaultValue: ctrl.defaultValue,
    required: ctrl.required,
    readOnly: ctrl.readOnly,
    maxLength: ctrl.maxLength,
    fontFamily: ctrl.fontFamily,
    fontSize: normalizeControlFontSize(ctrl.fontSize, ctrl.kind, height),
    bold: ctrl.bold,
    align: ctrl.align ?? "LEFT",
    labelPosition: ctrl.labelPosition ?? "NONE",
    labelWidth: ctrl.labelWidth,
    options: ctrl.options ? ctrl.options.map((o) => ({ ...o })) : undefined,
    radioDirection: ctrl.radioDirection,
    placeholder: savedPlaceholder(ctrl),
    borderWidth: ctrl.borderWidth,
    blockTexts: ctrl.blockTexts ? ctrl.blockTexts.map((t) => ({ ...t })) : undefined,
    blockFields: ctrl.blockFields?.map((f) => ({ ...f, placeholder: savedPlaceholder(f) })),
    blockLines: ctrl.blockLines ? ctrl.blockLines.map((l) => ({ ...l })) : undefined,
  };
}

export function createCanvasInstanceFromPreset(
  preset: PresetControlDefinition,
  page: CanvasPage,
  allPages: readonly CanvasPage[],
  opts?: { x?: number; y?: number },
): CanvasControl {
  const width = Math.min(preset.width, page.width);
  const height = Math.min(preset.height, page.height);
  const pos =
    opts?.x !== undefined && opts?.y !== undefined
      ? {
          x: clamp(opts.x, 0, Math.max(0, page.width - width)),
          y: clamp(opts.y, 0, Math.max(0, page.height - height)),
        }
      : findNextPlacement(page, width, height);

  return {
    instanceId: createUuid(),
    name: nextUniqueNameOnCanvas(allPages, preset.name),
    label: preset.label,
    kind: preset.kind,
    x: pos.x,
    y: pos.y,
    width,
    height,
    defaultValue: preset.defaultValue,
    required: preset.required,
    readOnly: preset.readOnly,
    maxLength: preset.maxLength,
    fontSize: preset.fontSize ?? 10.5,
    bold: preset.bold,
    align: preset.align ?? "LEFT",
    labelPosition: preset.labelPosition ?? "NONE",
    labelWidth: preset.labelWidth,
    options: preset.options ? preset.options.map((o) => ({ ...o })) : undefined,
    radioDirection: preset.radioDirection,
    placeholder: preset.placeholder,
  };
}

function deepUnwrap<T>(value: T): T {
  const raw = toRaw(value);
  if (Array.isArray(raw)) {
    return raw.map((item) => deepUnwrap(item)) as unknown as T;
  }
  if (raw && typeof raw === "object") {
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(raw)) {
      out[k] = deepUnwrap(v);
    }
    return out as T;
  }
  return raw;
}

export function cloneCanvasControl(
  source: CanvasControl,
  page: CanvasPage,
  allPages: readonly CanvasPage[],
): CanvasControl {
  const cloned = structuredClone(deepUnwrap(source));
  return {
    ...cloned,
    instanceId: createUuid(),
    sourceId: undefined,
    name: nextUniqueNameOnCanvas(allPages, source.name),
    x: Math.min(source.x + 16, Math.max(0, page.width - source.width)),
    y: Math.min(source.y + 16, Math.max(0, page.height - source.height)),
  };
}
