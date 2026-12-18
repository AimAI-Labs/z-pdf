import { toRaw } from "vue";

// Vue wraps replacement rows in proxies. Keep the input's key across both representations.
const keys = new WeakMap<object, number>();
let sequence = 0;

export function rowKey(row: object): number {
  const raw = toRaw(row);
  const key = keys.get(raw) ?? ++sequence;
  keys.set(raw, key);
  return key;
}

export function patchRow<T extends object>(rows: T[], index: number, patch: Partial<T>): T[] {
  return rows.map((row, i) => {
    if (i !== index) return row;
    const updated = { ...row, ...patch };
    keys.set(updated, rowKey(row));
    return updated;
  });
}
