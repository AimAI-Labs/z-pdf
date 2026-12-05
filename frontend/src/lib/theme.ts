import { readonly, ref } from "vue";

export type ThemeMode = "light" | "dark" | "system";
export type ResolvedTheme = "light" | "dark";

const STORAGE_KEY = "zpdf.theme";
const hasWindow = typeof window !== "undefined";
const systemQuery =
  hasWindow && typeof window.matchMedia === "function"
    ? window.matchMedia("(prefers-color-scheme: dark)")
    : undefined;

function isThemeMode(value: string | null): value is ThemeMode {
  return value === "light" || value === "dark" || value === "system";
}

function readStoredMode(): ThemeMode {
  try {
    const stored = hasWindow ? window.localStorage.getItem(STORAGE_KEY) : null;
    return isThemeMode(stored) ? stored : "system";
  } catch {
    return "system";
  }
}

function resolveTheme(mode: ThemeMode): ResolvedTheme {
  if (mode === "system") return systemQuery?.matches ? "dark" : "light";
  return mode;
}

const mode = ref<ThemeMode>(readStoredMode());
const resolved = ref<ResolvedTheme>(resolveTheme(mode.value));

export const themeMode = readonly(mode);
export const resolvedTheme = readonly(resolved);

function paintTheme(theme: ResolvedTheme) {
  const root = document.documentElement;
  root.classList.toggle("dark", theme === "dark");
  root.dataset.theme = theme;
  root.style.colorScheme = theme;
}

function onSystemChange() {
  if (mode.value !== "system") return;
  const next = resolveTheme("system");
  if (next === resolved.value) return;
  resolved.value = next;
  paintTheme(next);
}

function onStorageChange(event: StorageEvent) {
  if (event.key !== STORAGE_KEY) return;
  const nextMode = isThemeMode(event.newValue) ? event.newValue : "system";
  if (nextMode === mode.value) return;
  mode.value = nextMode;
  const next = resolveTheme(nextMode);
  resolved.value = next;
  paintTheme(next);
}

let initialized = false;

/** 在应用挂载前同步持久化主题，并监听系统外观变化。 */
export function initTheme() {
  if (!hasWindow || initialized) return;
  initialized = true;
  paintTheme(resolved.value);
  systemQuery?.addEventListener("change", onSystemChange);
  window.addEventListener("storage", onStorageChange);
}

interface RippleOrigin {
  x: number;
  y: number;
}

function prefersReducedMotion() {
  return (
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
}

let transitionRunning = false;

/**
 * 切换主题。支持 View Transitions 的浏览器会以点击位置为圆心做水滴扩散，
 * 不支持或用户偏好减少动态效果时直接切换。
 */
export function setThemeMode(next: ThemeMode, origin?: RippleOrigin) {
  if (!hasWindow || mode.value === next) return;

  mode.value = next;
  try {
    window.localStorage.setItem(STORAGE_KEY, next);
  } catch {
    // 隐私模式下写入失败时仍允许本次切换生效。
  }

  const nextResolved = resolveTheme(next);
  const changed = nextResolved !== resolved.value;
  resolved.value = nextResolved;
  if (!changed) return;

  if (typeof document.startViewTransition !== "function" || prefersReducedMotion()) {
    paintTheme(nextResolved);
    return;
  }

  if (transitionRunning) {
    paintTheme(nextResolved);
    return;
  }

  const root = document.documentElement;
  const x = origin?.x ?? window.innerWidth / 2;
  const y = origin?.y ?? window.innerHeight / 2;
  const radius = Math.hypot(
    Math.max(x, window.innerWidth - x),
    Math.max(y, window.innerHeight - y),
  );

  root.style.setProperty("--theme-ripple-x", `${x}px`);
  root.style.setProperty("--theme-ripple-y", `${y}px`);
  root.style.setProperty("--theme-ripple-radius", `${Math.ceil(radius)}px`);

  transitionRunning = true;
  const transition = document.startViewTransition(() => paintTheme(nextResolved));
  const cleanup = () => {
    transitionRunning = false;
    root.style.removeProperty("--theme-ripple-x");
    root.style.removeProperty("--theme-ripple-y");
    root.style.removeProperty("--theme-ripple-radius");
  };
  transition.finished.then(cleanup, cleanup);
}
