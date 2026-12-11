import { parseBulkFieldPaste } from "../fieldBulkTools";
import type { Field, FieldValue } from "../types";

export type StressPreset = "overflow" | "cjkRare" | "emptyRequired";

export interface FieldOverflowInfo {
  estimatedUnits: number;
  capacityUnits: number;
  exceedsMaxLength: boolean;
  ratio: number;
}

const RARE_CJK_SAMPLE = "𠮷𠀀饕餮龘靐￥€§№—《》【】";
const OVERFLOW_CHUNK = "测试溢出边界TestBoundary1234567890甲乙丙丁";

function estimateTextUnits(text: string): number {
  let units = 0;
  for (const ch of text) {
    const code = ch.codePointAt(0) ?? 0;
    units += code > 0x7f ? 1.0 : 0.56;
  }
  return units;
}

export function estimateFieldOverflow(
  field: Field,
  value: FieldValue | null | undefined,
): FieldOverflowInfo | undefined {
  if (field.kind !== "TEXT" || typeof value !== "string" || value.length === 0) {
    return undefined;
  }
  const exceedsMaxLength = Boolean(
    field.maxLength && field.maxLength > 0 && value.length > field.maxLength,
  );
  if (field.widgets.length === 0) {
    return exceedsMaxLength
      ? {
          estimatedUnits: value.length,
          capacityUnits: field.maxLength ?? 0,
          exceedsMaxLength: true,
          ratio: 1.5,
        }
      : undefined;
  }

  let minCapacity = Number.POSITIVE_INFINITY;
  for (const widget of field.widgets) {
    const rect = widget.rect;
    if (!rect || rect.length < 4) continue;
    const width = Math.abs((rect[2] ?? 0) - (rect[0] ?? 0));
    const height = Math.abs((rect[3] ?? 0) - (rect[1] ?? 0));
    if (width <= 2 || height <= 2) continue;
    const fontSize = field.multiline ? 10.5 : Math.min(12, Math.max(7.5, height * 0.58));
    const lines = field.multiline ? Math.max(1, Math.floor((height - 4) / (fontSize * 1.2))) : 1;
    const cols = Math.max(1, (width - 6) / fontSize);
    minCapacity = Math.min(minCapacity, cols * lines);
  }

  if (!Number.isFinite(minCapacity)) {
    return undefined;
  }

  const estimatedUnits = estimateTextUnits(value);
  const ratio = estimatedUnits / Math.max(0.5, minCapacity);
  if (!exceedsMaxLength && ratio <= 1.04) {
    return undefined;
  }
  return {
    estimatedUnits: Number(estimatedUnits.toFixed(1)),
    capacityUnits: Number(minCapacity.toFixed(1)),
    exceedsMaxLength,
    ratio: Number(ratio.toFixed(2)),
  };
}

export function estimateFieldOverflows(
  fields: readonly Field[],
  draft: ReadonlyMap<string, FieldValue>,
): Map<string, FieldOverflowInfo> {
  const result = new Map<string, FieldOverflowInfo>();
  for (const field of fields) {
    const val = draft.get(field.fullName) ?? field.value;
    const info = estimateFieldOverflow(field, val);
    if (info) result.set(field.fullName, info);
  }
  return result;
}

export function exportFieldsJson(
  fields: readonly Field[],
  draft: ReadonlyMap<string, FieldValue>,
): string {
  const payload: Record<string, FieldValue> = {};
  for (const field of fields) {
    if (field.readOnly || field.kind === "SIGNATURE" || field.kind === "UNSUPPORTED") continue;
    const current = draft.get(field.fullName) ?? field.value;
    payload[field.fullName] = current ?? (field.kind === "CHECKBOX" ? false : "");
  }
  return JSON.stringify(payload, null, 2);
}

export function generateStressJson(fields: readonly Field[], preset: StressPreset): string {
  const payload: Record<string, FieldValue> = {};
  for (const field of fields) {
    if (field.readOnly || field.kind === "SIGNATURE" || field.kind === "UNSUPPORTED") continue;
    if (preset === "emptyRequired") {
      payload[field.fullName] = field.kind === "CHECKBOX" ? false : "";
      continue;
    }
    if (field.kind === "CHECKBOX") {
      payload[field.fullName] = true;
      continue;
    }
    if (field.kind === "SELECT" || field.kind === "RADIO") {
      const sorted = [...field.options].sort((a, b) => b.label.length - a.label.length);
      payload[field.fullName] = sorted[0]?.value ?? "";
      continue;
    }
    if (preset === "cjkRare") {
      const raw = `${RARE_CJK_SAMPLE}（${field.fullName}）`;
      payload[field.fullName] =
        field.maxLength && field.maxLength > 0 ? raw.slice(0, field.maxLength) : raw;
      continue;
    }
    // overflow preset
    const targetLen =
      field.maxLength && field.maxLength > 0 ? field.maxLength : field.multiline ? 160 : 64;
    let repeated = "";
    while (repeated.length < targetLen) {
      repeated += OVERFLOW_CHUNK;
    }
    payload[field.fullName] = repeated.slice(0, targetLen);
  }
  return JSON.stringify(payload, null, 2);
}

export function inspectStressPayload(
  rawJson: string,
  fields: readonly Field[],
): {
  valid: boolean;
  entries: Array<{ fullName: string; value: FieldValue }>;
  unmatched: string[];
  overflowFields: Array<{ fullName: string; info: FieldOverflowInfo }>;
} {
  const trimmed = rawJson.trim();
  if (!trimmed.startsWith("{")) {
    return { valid: false, entries: [], unmatched: [], overflowFields: [] };
  }
  try {
    const parsed = JSON.parse(trimmed) as unknown;
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return { valid: false, entries: [], unmatched: [], overflowFields: [] };
    }
  } catch {
    return { valid: false, entries: [], unmatched: [], overflowFields: [] };
  }

  const parsed = parseBulkFieldPaste(trimmed, fields);
  const fieldMap = new Map(fields.map((field) => [field.fullName, field]));
  const overflowFields: Array<{ fullName: string; info: FieldOverflowInfo }> = [];
  for (const entry of parsed.entries) {
    const field = fieldMap.get(entry.fullName);
    if (!field) continue;
    const info = estimateFieldOverflow(field, entry.value);
    if (info) {
      overflowFields.push({ fullName: entry.fullName, info });
    }
  }
  return {
    valid: true,
    entries: parsed.entries,
    unmatched: parsed.unmatched,
    overflowFields,
  };
}
