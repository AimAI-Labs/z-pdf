import { onBeforeUnmount, ref } from "vue";
import { toast } from "@/components/ui/toast";

let lastCopiedText: string | null = null;

/** 最近一次由本应用写入剪贴板的文本，用于跳过对自身复制内容的重复识别。 */
export function getLastCopiedText(): string | null {
  return lastCopiedText;
}

export interface ClipboardCopyOptions {
  resetMs?: number;
  successMessage?: string;
  errorMessage?: string;
}

export function useClipboardCopy(defaults: ClipboardCopyOptions = {}) {
  const {
    resetMs = 1500,
    successMessage = "已复制到剪贴板。",
    errorMessage = "浏览器拒绝访问剪贴板。",
  } = defaults;

  const copiedKey = ref<string | null>(null);
  let copiedTimer: number | undefined;

  function clearTimer(): void {
    if (copiedTimer !== undefined) {
      window.clearTimeout(copiedTimer);
      copiedTimer = undefined;
    }
  }

  function markCopied(key: string): void {
    copiedKey.value = key;
    clearTimer();
    copiedTimer = window.setTimeout(() => {
      copiedKey.value = null;
      copiedTimer = undefined;
    }, resetMs);
  }

  async function copy(
    text: string,
    key?: string,
    overrideSuccessMessage?: string,
  ): Promise<boolean> {
    try {
      await navigator.clipboard.writeText(text);
      lastCopiedText = text;
      if (key) markCopied(key);
      if (overrideSuccessMessage ?? successMessage) {
        toast.success(overrideSuccessMessage ?? successMessage);
      }
      return true;
    } catch {
      toast.error(errorMessage);
      return false;
    }
  }

  onBeforeUnmount(clearTimer);

  return {
    copiedKey,
    copy,
  };
}
