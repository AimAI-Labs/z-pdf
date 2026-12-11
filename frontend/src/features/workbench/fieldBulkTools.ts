import type { Field, FieldValue } from "./types";

export interface ParsedFieldPaste {
  entries: Array<{ fullName: string; value: FieldValue }>;
  unmatched: string[];
  format: "json" | "tsv" | "kv";
}

function coerceFieldValue(field: Field, raw: unknown): FieldValue | undefined {
  if (field.kind === "CHECKBOX") {
    if (typeof raw === "boolean") return raw;
    if (typeof raw === "number") return raw !== 0;
    if (typeof raw === "string") {
      const normalized = raw.trim().toLowerCase();
      if (["true", "1", "yes", "on", "checked", "是", "勾选", "√"].includes(normalized)) {
        return true;
      }
      if (["false", "0", "no", "off", "unchecked", "", "否", "未勾选"].includes(normalized)) {
        return false;
      }
    }
    return undefined;
  }

  if (field.kind === "SIGNATURE" || field.kind === "UNSUPPORTED") {
    return undefined;
  }

  const text = raw === null || raw === undefined ? "" : String(raw);
  if (field.kind === "SELECT" || field.kind === "RADIO") {
    const byValue = field.options.find((opt) => opt.value === text);
    if (byValue) return byValue.value;
    const byLabel = field.options.find((opt) => opt.label === text);
    if (byLabel) return byLabel.value;
    return field.options.length === 0 ? text : undefined;
  }
  return field.maxLength && field.maxLength > 0 ? text.slice(0, field.maxLength) : text;
}

/**
 * 解析剪贴板粘贴的 JSON 对象、TSV（Excel 两列）或 key=value 行，映射为可写入草稿的字段变更。
 */
export function parseBulkFieldPaste(rawText: string, fields: readonly Field[]): ParsedFieldPaste {
  const trimmed = rawText.trim();
  const fieldMap = new Map(fields.map((field) => [field.fullName, field]));
  const rawPairs: Array<[string, unknown]> = [];
  let format: ParsedFieldPaste["format"] = "tsv";

  if (trimmed.startsWith("{")) {
    try {
      const parsed = JSON.parse(trimmed) as unknown;
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
        format = "json";
        for (const [key, val] of Object.entries(parsed)) {
          rawPairs.push([key, val]);
        }
      }
    } catch {
      // Fall through to line-based parsing
    }
  }

  if (rawPairs.length === 0) {
    const lines = trimmed.split(/\r?\n/).filter((line) => line.trim().length > 0);
    for (const line of lines) {
      if (line.includes("\t")) {
        format = "tsv";
        const tabIndex = line.indexOf("\t");
        const key = line.slice(0, tabIndex).trim();
        const val = line.slice(tabIndex + 1);
        if (key) rawPairs.push([key, val]);
      } else {
        const eqIndex = line.indexOf("=");
        const colonIndex = line.indexOf(":");
        const sepIndex =
          eqIndex > 0 && (colonIndex < 0 || eqIndex < colonIndex) ? eqIndex : colonIndex;
        if (sepIndex > 0) {
          format = "kv";
          const key = line.slice(0, sepIndex).trim();
          const val = line.slice(sepIndex + 1).trim();
          if (key) rawPairs.push([key, val]);
        }
      }
    }
  }

  const entries: Array<{ fullName: string; value: FieldValue }> = [];
  const unmatched: string[] = [];

  for (const [key, rawVal] of rawPairs) {
    const field = fieldMap.get(key);
    if (!field || field.readOnly) {
      unmatched.push(key);
      continue;
    }
    const coerced = coerceFieldValue(field, rawVal);
    if (coerced === undefined) {
      unmatched.push(key);
      continue;
    }
    entries.push({ fullName: field.fullName, value: coerced });
  }

  return { entries, unmatched, format };
}

export function formatFieldValueForDisplay(
  field: Field,
  value: FieldValue | null | undefined,
): string {
  if (value === null || value === undefined) return "—";
  if (typeof value === "boolean") return value ? "已勾选" : "未勾选";
  const matched = field.options.find((option) => option.value === value);
  return matched ? matched.label : String(value);
}
