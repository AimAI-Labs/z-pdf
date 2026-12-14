import { onBeforeUnmount, onMounted } from "vue";
import { decodePdf, maxPdfBytes, pdfDataUrlPrefix } from "@/features/base64/pdfBase64";
import { getLastCopiedText } from "@/lib/clipboard";

export interface ClipboardPdfCandidate {
  bytes: Uint8Array<ArrayBuffer>;
  size: number;
}

export interface UseClipboardPdfDetectionOptions {
  /** 仅在返回 true 时读取剪贴板，例如弹窗、忙碌或存在未应用草稿时跳过。 */
  enabled: () => boolean;
  onDetected: (candidate: ClipboardPdfCandidate) => void;
}

/** 两次读取的最小间隔，避免焦点与首次交互事件叠加读取。 */
const retryDelayMs = 1500;

/**
 * 在页面获得焦点或首次交互时读取剪贴板，识别其中的 PDF Base64 与 PDF Data URL。
 * 浏览器未授予剪贴板读取权限、内容不是 PDF 或超过 8 MiB 时静默跳过。
 */
export function useClipboardPdfDetection(options: UseClipboardPdfDetectionOptions) {
  let lastSignature: string | null = null;
  let reading = false;
  let blockedUntil = 0;

  function signatureOf(compact: string): string {
    return `${compact.length}:${compact.slice(0, 32)}:${compact.slice(-32)}`;
  }

  function matchPdfBase64(text: string): string | null {
    const compact = text.replace(/\s+/g, "");
    if (!compact || compact.length < 64 || compact.length % 4 !== 0) return null;
    const isDataUrl = compact.slice(0, 5).toLowerCase() === "data:";
    if (isDataUrl && !compact.toLowerCase().startsWith(pdfDataUrlPrefix)) return null;
    const body = isDataUrl ? compact.slice(pdfDataUrlPrefix.length) : compact;
    if (!/^[A-Za-z0-9+/]+={0,2}$/.test(body)) return null;
    // "%PDF-" 的 Base64 前缀为 JVBERi，先用廉价判断过滤普通文本，避免大段无谓解码。
    if (!body.startsWith("JVBERi")) return null;
    return compact;
  }

  async function check(): Promise<void> {
    if (reading || !options.enabled() || !navigator.clipboard?.readText) return;
    if (Date.now() < blockedUntil) return;
    reading = true;
    try {
      const text = await navigator.clipboard.readText();
      const compact = matchPdfBase64(text);
      if (!compact || compact === getLastCopiedText()) return;
      const signature = signatureOf(compact);
      if (signature === lastSignature) return;
      lastSignature = signature;
      const bytes = decodePdf(compact);
      if (bytes.byteLength > maxPdfBytes) return;
      options.onDetected({ bytes, size: bytes.byteLength });
    } catch {
      // 未授权、页面未聚焦或内容不可解析时保持静默，等待下一次焦点或交互。
    } finally {
      reading = false;
      blockedUntil = Date.now() + retryDelayMs;
    }
  }

  function handleFocus(): void {
    void check();
  }

  function handleVisibilityChange(): void {
    if (document.visibilityState === "visible") void check();
  }

  onMounted(() => {
    window.addEventListener("focus", handleFocus);
    document.addEventListener("visibilitychange", handleVisibilityChange);
    // 首次交互提供读取剪贴板所需的用户手势，同时避免页面加载即弹出权限请求。
    window.addEventListener("pointerdown", handleFocus, { once: true });
    window.addEventListener("keydown", handleFocus, { once: true });
  });

  onBeforeUnmount(() => {
    window.removeEventListener("focus", handleFocus);
    document.removeEventListener("visibilitychange", handleVisibilityChange);
    window.removeEventListener("pointerdown", handleFocus);
    window.removeEventListener("keydown", handleFocus);
  });
}
