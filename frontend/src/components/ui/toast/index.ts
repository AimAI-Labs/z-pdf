import { createToastManager } from "reka-ui";

export { default as Toaster } from "./Toaster.vue";

export type ToastTone = "default" | "success" | "error" | "warning" | "info";

export const toastManager = createToastManager();

/**
 * 相同通知的去抖窗口（毫秒）。
 *
 * 语义为 leading-edge：首条立即展示，窗口期内同内容的重复调用被丢弃；
 * 重复调用会顺延窗口，因此连续刷屏（如连点按钮、批量失败）只会保留一条。
 */
const DEDUPE_WINDOW_MS = 1500;

interface DedupeEntry {
  id: string;
  /** 最近一次触发时间，用于顺延窗口。 */
  touchedAt: number;
}

const dedupeEntries = new Map<string, DedupeEntry>();

function dedupeKey(status: ToastTone, title: string | undefined, description: string) {
  return `${status}\u0000${title ?? ""}\u0000${description}`;
}

function pruneDedupeEntries(now: number) {
  for (const [key, entry] of dedupeEntries) {
    if (now - entry.touchedAt >= DEDUPE_WINDOW_MS) dedupeEntries.delete(key);
  }
}

function rememberToast(key: string, id: string, now: number) {
  dedupeEntries.set(key, { id, touchedAt: now });
}

function forgetToast(id: string | undefined) {
  if (!id) {
    dedupeEntries.clear();
    return;
  }
  for (const [key, entry] of dedupeEntries) {
    if (entry.id === id) dedupeEntries.delete(key);
  }
}

function show(
  status: ToastTone,
  description: string,
  options?: { title?: string; duration?: number; type?: "foreground" | "background" },
) {
  const now = Date.now();
  pruneDedupeEntries(now);

  const title = options?.title;
  const key = dedupeKey(status, title, description);
  const existing = dedupeEntries.get(key);
  if (existing) {
    existing.touchedAt = now;
    return existing.id;
  }

  const id = toastManager.add({
    title,
    description,
    status,
    duration: options?.duration,
    type: options?.type ?? (status === "error" ? "foreground" : "background"),
  });
  rememberToast(key, id, now);
  return id;
}

export const toast = {
  message(description: string, title?: string) {
    return show("default", description, { title, duration: 4000 });
  },
  info(description: string, title?: string) {
    return show("info", description, { title, duration: 4000 });
  },
  success(description: string, title?: string) {
    return show("success", description, { title, duration: 4000 });
  },
  warning(description: string, title?: string) {
    return show("warning", description, { title, duration: 5000 });
  },
  error(description: string, title?: string) {
    return show("error", description, { title, duration: 6000, type: "foreground" });
  },
  dismiss(id?: string) {
    forgetToast(id);
    toastManager.close(id);
  },
};
