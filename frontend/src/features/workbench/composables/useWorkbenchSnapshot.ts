import { computed, onBeforeUnmount, ref, shallowRef, watch, type Ref } from "vue";
import { toast } from "@/components/ui/toast";
import { triggerPdfDownload } from "@/lib/download";
import {
  clearCachedPdfs,
  computePdfSha256,
  deleteCachedPdf,
  errorText,
  fetchCachedPdf,
  fetchRecentPdfs,
  inspectCachedPdf,
  inspectPdf,
  RequestError,
  type BinaryPdfResult,
  type InspectResult,
  type RecentPdf,
} from "../api";
import { usePdfLayers } from "./usePdfLayers";

export type SnapshotKind =
  | "LOCAL_PREVIEW"
  | "ORIGINAL"
  | "EDITED"
  | "SIGNED"
  | "MOCK_STAMPED"
  | "REVISION";

export interface PdfSnapshot {
  key: string;
  cacheKey?: string;
  cacheHit?: boolean;
  filename: string;
  bytes: Uint8Array;
  pageCount?: number;
  dynamicXfa?: boolean;
  inspected?: InspectResult;
  kind: SnapshotKind;
}

const MAX_PDF_BYTES = 25 * 1024 * 1024;
const MAX_IN_MEMORY_SNAPSHOTS = 5;
const MAX_RECENT_BYTES = 50 * 1024 * 1024;
const recentPdfs = shallowRef<readonly RecentPdf[]>([]);
const recentSnapshots = new Map<string, PdfSnapshot>();
// Shared with the list so older responses cannot undo a refresh or local change.
let recentVersion = 0;

function toRecentEntry(snapshot: PdfSnapshot, result: InspectResult): RecentPdf {
  const signatureLocateMethods = [
    ...new Set((result.signatures ?? []).map((sig) => sig.locateMethod)),
  ];
  return {
    sha256: result.sha256,
    name: snapshot.filename,
    byteLength: result.byteLength,
    pageCount: snapshot.pageCount ?? result.pageCount,
    format: result.format,
    parsedAt: new Date().toISOString(),
    hasSignature: result.hasSignature,
    signatureLocateMethods,
  };
}

function rememberParsedPdf(snapshot: PdfSnapshot, result: InspectResult): void {
  recentVersion += 1;
  const sha256 = result.sha256;
  recentSnapshots.delete(sha256);
  recentSnapshots.set(sha256, snapshot);
  let retainedBytes = 0;
  for (const item of recentSnapshots.values()) retainedBytes += item.bytes.buffer.byteLength;
  const evictedLocal = new Set<string>();
  for (const [key, oldest] of recentSnapshots) {
    if (recentSnapshots.size <= MAX_IN_MEMORY_SNAPSHOTS && retainedBytes <= MAX_RECENT_BYTES) break;
    retainedBytes -= oldest.bytes.buffer.byteLength;
    recentSnapshots.delete(key);
    if (!oldest.cacheKey) evictedLocal.add(key);
  }
  const entry = toRecentEntry(snapshot, result);
  recentPdfs.value = [
    entry,
    ...recentPdfs.value.filter(
      (recent) => recent.sha256 !== sha256 && !evictedLocal.has(recent.sha256),
    ),
  ];
}

function forgetRecentPdf(sha256: string): void {
  recentVersion += 1;
  recentSnapshots.delete(sha256);
  recentPdfs.value = recentPdfs.value.filter((recent) => recent.sha256 !== sha256);
}

export interface ResetEditingOptions {
  preserveTextEdit?: boolean;
}

export interface UseWorkbenchSnapshotOptions {
  page: Ref<number>;
  tab: Ref<string>;
  layersPanelActive: Ref<boolean>;
  cacheEnabled?: Ref<boolean>;
  lifetimeSignal: AbortSignal;
  onResetEditingState: (options?: ResetEditingOptions) => void;
  onCloseBase64: () => void;
  askDiscard: (title: string, description: string, accept: () => void) => void;
}

export function useWorkbenchSnapshot(options: UseWorkbenchSnapshotOptions) {
  const originalSnapshot = shallowRef<PdfSnapshot>();
  const currentSnapshot = shallowRef<PdfSnapshot>();
  const busy = ref(false);
  const inspecting = ref(false);
  const deletingCacheKeys = ref<ReadonlySet<string>>(new Set());
  const clearingCache = ref(false);
  const {
    revisionSnapshot,
    handleRevisionPreviewLoaded,
    retryRevisionInspect,
    resetLayersState,
    ...pdfLayers
  } = usePdfLayers({ currentSnapshot, panelActive: options.layersPanelActive });
  const displayedSnapshot = computed(() => revisionSnapshot.value ?? currentSnapshot.value);
  const revisionPreview = computed(() => displayedSnapshot.value?.kind === "REVISION");
  const writeSnapshot = computed(() => (revisionPreview.value ? undefined : currentSnapshot.value));

  watch(
    () => displayedSnapshot.value?.key,
    () => {
      const pageCount = displayedSnapshot.value?.pageCount;
      if (pageCount !== undefined) clampPage(pageCount);
    },
  );

  let snapshotSeq = 0;
  let inspectRequest: AbortController | undefined;

  const canRestoreOriginal = computed(
    () =>
      Boolean(originalSnapshot.value) &&
      Boolean(currentSnapshot.value) &&
      currentSnapshot.value?.key !== originalSnapshot.value?.key,
  );

  function nextSnapshotKey(tag: string): string {
    snapshotSeq += 1;
    return `${snapshotSeq}-${tag}`;
  }

  function abortInspect(): void {
    inspectRequest?.abort();
    inspectRequest = undefined;
  }

  function clampPage(pageCount: number): void {
    options.page.value = Math.min(options.page.value, Math.max(1, pageCount));
  }

  function stripSnapshotCacheKey(
    snapshot: PdfSnapshot | undefined,
    targetSha256?: string,
  ): PdfSnapshot | undefined {
    if (!snapshot?.cacheKey) return snapshot;
    if (targetSha256 !== undefined && snapshot.cacheKey !== targetSha256) return snapshot;
    return { ...snapshot, cacheKey: undefined, cacheHit: false };
  }

  function clearSnapshotCacheKey(sha256?: string): void {
    const nextOriginal = stripSnapshotCacheKey(originalSnapshot.value, sha256);
    if (nextOriginal !== originalSnapshot.value) {
      originalSnapshot.value = nextOriginal;
    }
    const nextCurrent = stripSnapshotCacheKey(currentSnapshot.value, sha256);
    if (nextCurrent !== currentSnapshot.value) {
      currentSnapshot.value = nextCurrent;
    }
  }

  function resetEditingState(resetOptions?: ResetEditingOptions): void {
    resetLayersState();
    options.onResetEditingState(resetOptions);
  }

  function showOriginal(snapshot: PdfSnapshot): void {
    originalSnapshot.value = snapshot;
    currentSnapshot.value = snapshot;
    resetEditingState();
    options.page.value = 1;
    options.tab.value = "fields";
  }

  async function loadRecentPdfs(): Promise<void> {
    const version = ++recentVersion;
    try {
      const serverItems = await fetchRecentPdfs(undefined, options.lifetimeSignal);
      if (options.lifetimeSignal.aborted || version !== recentVersion) return;
      const seen = new Set(serverItems.map((item) => item.sha256));
      const localOnly = recentPdfs.value.filter(
        (item) => !seen.has(item.sha256) && recentSnapshots.has(item.sha256),
      );
      recentPdfs.value = [...serverItems, ...localOnly];
    } catch {
      // 刷新失败时保留内存已有列表，避免与健康检查重复弹出错误提示。
    }
  }

  async function performOpenRecentPdf(sha256: string): Promise<void> {
    if (
      busy.value ||
      inspecting.value ||
      clearingCache.value ||
      deletingCacheKeys.value.has(sha256)
    ) {
      return;
    }
    const cached = recentSnapshots.get(sha256);
    if (cached?.inspected) {
      rememberParsedPdf(cached, cached.inspected);
      showOriginal({
        ...cached,
        key: nextSnapshotKey(cached.inspected.sha256),
        cacheHit: false,
      });
      options.onCloseBase64();
      return;
    }

    const entry = recentPdfs.value.find((item) => item.sha256 === sha256);
    if (!entry) return;

    abortInspect();
    const request = new AbortController();
    inspectRequest = request;
    inspecting.value = true;

    try {
      const [binary, result] = await Promise.all([
        fetchCachedPdf(sha256, entry.name, request.signal),
        inspectCachedPdf(sha256, entry.name, request.signal),
      ]);
      if (request.signal.aborted) return;
      const snapshot: PdfSnapshot = {
        key: nextSnapshotKey(result.sha256),
        cacheKey: result.cached ? result.sha256 : undefined,
        cacheHit: true,
        filename: result.name || binary.filename || entry.name,
        bytes: binary.bytes,
        pageCount: result.pageCount,
        inspected: result,
        kind: "ORIGINAL",
      };
      rememberParsedPdf(snapshot, result);
      showOriginal(snapshot);
      options.onCloseBase64();
      toast.success("已从服务端缓存恢复 PDF 并完成解析。");
    } catch (failure) {
      if (!request.signal.aborted) {
        if (failure instanceof RequestError && failure.problem.code === "PDF_CACHE_MISS") {
          forgetRecentPdf(sha256);
        }
        toast.error(errorText(failure));
      }
    } finally {
      if (!request.signal.aborted) {
        inspecting.value = false;
      }
    }
  }

  function openRecentPdf(sha256: string): void {
    if (busy.value || inspecting.value) return;
    if (currentSnapshot.value?.inspected?.sha256 === sha256) {
      toast.info("当前已打开该 PDF。");
      return;
    }
    if (currentSnapshot.value) {
      options.askDiscard(
        "放弃未应用的修改？",
        "切换最近解析的 PDF 后，当前字段草稿将被清空。",
        () => {
          void performOpenRecentPdf(sha256);
        },
      );
      return;
    }
    void performOpenRecentPdf(sha256);
  }

  function closeCurrentPdf(): void {
    if (!currentSnapshot.value || busy.value || inspecting.value) return;
    options.askDiscard("放弃未应用的修改？", "关闭 PDF 后，当前字段草稿将被清空。", () => {
      originalSnapshot.value = undefined;
      currentSnapshot.value = undefined;
      resetEditingState();
      options.onCloseBase64();
      void loadRecentPdfs();
    });
  }

  async function deleteRecentPdf(sha256: string): Promise<void> {
    if (
      busy.value ||
      inspecting.value ||
      clearingCache.value ||
      deletingCacheKeys.value.has(sha256)
    ) {
      return;
    }
    const nextDeleting = new Set(deletingCacheKeys.value);
    nextDeleting.add(sha256);
    deletingCacheKeys.value = nextDeleting;
    try {
      if (options.cacheEnabled?.value !== false) {
        await deleteCachedPdf(sha256, options.lifetimeSignal);
      }
      if (options.lifetimeSignal.aborted) return;
      forgetRecentPdf(sha256);
      clearSnapshotCacheKey(sha256);
      toast.success("已删除该缓存 PDF。");
    } catch (failure) {
      if (!options.lifetimeSignal.aborted) {
        toast.error(errorText(failure));
      }
    } finally {
      const remaining = new Set(deletingCacheKeys.value);
      remaining.delete(sha256);
      deletingCacheKeys.value = remaining;
    }
  }

  async function clearRecentPdfs(): Promise<void> {
    if (
      busy.value ||
      inspecting.value ||
      clearingCache.value ||
      deletingCacheKeys.value.size > 0 ||
      recentPdfs.value.length === 0
    ) {
      return;
    }
    clearingCache.value = true;
    try {
      const result =
        options.cacheEnabled?.value !== false
          ? await clearCachedPdfs(options.lifetimeSignal)
          : { deleted: recentPdfs.value.length, skipped: 0 };
      if (options.lifetimeSignal.aborted) return;
      recentVersion += 1;
      recentSnapshots.clear();
      clearSnapshotCacheKey();
      if (result.skipped > 0) {
        recentPdfs.value = [];
        await loadRecentPdfs();
        toast.info(`已清空 ${result.deleted} 份缓存，另有 ${result.skipped} 份正在处理中未删除。`);
      } else {
        recentPdfs.value = [];
        toast.success("已清空全部缓存 PDF。");
      }
    } catch (failure) {
      if (!options.lifetimeSignal.aborted) {
        toast.error(errorText(failure));
      }
    } finally {
      clearingCache.value = false;
    }
  }

  async function openLocalFile(file: File): Promise<void> {
    if (busy.value || inspecting.value) return;
    if (file.size === 0) {
      toast.error("请选择有效的 PDF 文件。");
      return;
    }
    if (file.size > MAX_PDF_BYTES) {
      toast.error("文件超过 25 MiB 上限。");
      return;
    }

    abortInspect();
    const request = new AbortController();
    inspectRequest = request;
    inspecting.value = true;

    try {
      const bytes = new Uint8Array(await file.arrayBuffer());
      if (request.signal.aborted) return;
      const localSha256 =
        options.cacheEnabled?.value !== false ? await computePdfSha256(bytes) : undefined;
      if (request.signal.aborted) return;
      const result = await inspectPdf(bytes, file.name, request.signal, localSha256);
      if (request.signal.aborted) return;
      const snapshot: PdfSnapshot = {
        key: nextSnapshotKey(result.sha256),
        cacheKey: result.cached ? result.sha256 : undefined,
        cacheHit: result.cacheHit === true,
        filename: result.name || file.name,
        bytes,
        pageCount: result.pageCount,
        inspected: result,
        kind: "ORIGINAL",
      };
      rememberParsedPdf(snapshot, result);
      showOriginal(snapshot);
      toast.success(
        result.cacheHit
          ? "已命中服务端缓存，跳过重复上传并完成解析。"
          : result.cached
            ? "PDF 已载入并完成解析（已加入服务端临时缓存，按配置定时清理）。"
            : "PDF 已在本地载入并完成解析（服务端不保存文件）。",
      );
    } catch (failure) {
      if (!request.signal.aborted) {
        toast.error(errorText(failure));
      }
    } finally {
      if (!request.signal.aborted) {
        inspecting.value = false;
      }
    }
  }

  function loadLocalPreview(payload: { bytes: Uint8Array; filename: string }): void {
    abortInspect();
    inspecting.value = false;
    originalSnapshot.value = undefined;
    currentSnapshot.value = {
      key: nextSnapshotKey("local"),
      filename: payload.filename,
      bytes: payload.bytes,
      kind: "LOCAL_PREVIEW",
    };
    resetEditingState();
    options.page.value = 1;
    options.tab.value = "fields";
  }

  function handlePreviewLoaded(snapshotKey: string, pageCount: number, dynamic: boolean): void {
    const snapshot = displayedSnapshot.value;
    if (!snapshot || snapshot.key !== snapshotKey) return;
    if (snapshot.kind === "REVISION") {
      handleRevisionPreviewLoaded(snapshotKey, pageCount, dynamic);
    } else {
      currentSnapshot.value = { ...snapshot, pageCount, dynamicXfa: dynamic };
    }
    clampPage(pageCount);
  }

  function inspectDisplayedPdf(): void {
    if (revisionPreview.value) retryRevisionInspect();
    else void inspectCurrentSnapshot();
  }

  async function inspectCurrentSnapshot(): Promise<void> {
    const snapshot = currentSnapshot.value;
    if (!snapshot || snapshot.inspected || busy.value || inspecting.value) return;
    if (snapshot.bytes.byteLength > MAX_PDF_BYTES) {
      toast.error("文件超过 25 MiB 上限。");
      return;
    }

    abortInspect();
    const request = new AbortController();
    inspectRequest = request;
    inspecting.value = true;
    const targetKey = snapshot.key;

    try {
      const localSha256 =
        options.cacheEnabled?.value !== false ? await computePdfSha256(snapshot.bytes) : undefined;
      if (request.signal.aborted || currentSnapshot.value?.key !== targetKey) return;
      const result = await inspectPdf(
        snapshot.bytes,
        snapshot.filename,
        request.signal,
        localSha256,
      );
      if (request.signal.aborted || currentSnapshot.value?.key !== targetKey) return;
      const upgraded: PdfSnapshot = {
        ...currentSnapshot.value,
        key: nextSnapshotKey(result.sha256),
        cacheKey: result.cached ? result.sha256 : undefined,
        cacheHit: result.cacheHit === true,
        filename: result.name || snapshot.filename,
        pageCount: currentSnapshot.value.pageCount ?? result.pageCount,
        inspected: result,
        kind: "ORIGINAL",
      };
      originalSnapshot.value = upgraded;
      currentSnapshot.value = upgraded;
      rememberParsedPdf(upgraded, result);
      resetEditingState();
      options.page.value = Math.min(options.page.value, Math.max(1, upgraded.pageCount ?? 0));
      options.tab.value = "fields";
      options.onCloseBase64();
      toast.success(
        result.cacheHit
          ? "已命中服务端缓存，完成字段与签章能力解析。"
          : "已完成字段与签章能力解析。",
      );
    } catch (failure) {
      if (!request.signal.aborted) {
        toast.error(errorText(failure));
      }
    } finally {
      if (!request.signal.aborted) {
        inspecting.value = false;
      }
    }
  }

  async function commitBinaryResult(
    result: BinaryPdfResult,
    kind: Extract<SnapshotKind, "EDITED" | "SIGNED" | "MOCK_STAMPED">,
    isCurrent: () => boolean,
    resetOptions?: ResetEditingOptions,
  ): Promise<PdfSnapshot | undefined> {
    const reinspected = await inspectPdf(
      result.bytes,
      result.filename,
      options.lifetimeSignal,
      result.cached ? result.sha256 : undefined,
    );
    if (options.lifetimeSignal.aborted || !isCurrent()) return undefined;
    const nextSnapshot: PdfSnapshot = {
      key: nextSnapshotKey(reinspected.sha256),
      cacheKey: reinspected.cached ? reinspected.sha256 : undefined,
      cacheHit: reinspected.cacheHit === true,
      filename: result.filename,
      bytes: result.bytes,
      pageCount: reinspected.pageCount,
      inspected: reinspected,
      kind,
    };
    currentSnapshot.value = nextSnapshot;
    rememberParsedPdf(nextSnapshot, reinspected);
    resetEditingState(resetOptions);
    return nextSnapshot;
  }

  function restoreOriginal(): void {
    const original = originalSnapshot.value;
    if (!original || busy.value || inspecting.value) return;
    options.askDiscard(
      "恢复到最初打开的原件？",
      "当前编辑或签章结果将被替换为本次打开的原件。",
      () => {
        currentSnapshot.value = original;
        resetEditingState();
        options.page.value = 1;
        toast.info("已恢复至最初打开的本地原件。");
      },
    );
  }

  function downloadDisplayedPdf(): void {
    const snapshot = displayedSnapshot.value;
    if (!snapshot) return;
    triggerPdfDownload(snapshot.bytes, snapshot.filename);
  }

  onBeforeUnmount(abortInspect);

  return {
    currentSnapshot,
    displayedSnapshot,
    revisionPreview,
    writeSnapshot,
    pdfLayers,
    recentPdfs,
    deletingCacheKeys,
    clearingCache,
    canRestoreOriginal,
    busy,
    inspecting,
    loadRecentPdfs,
    openLocalFile,
    openRecentPdf,
    deleteRecentPdf,
    clearRecentPdfs,
    closeCurrentPdf,
    loadLocalPreview,
    handlePreviewLoaded,
    inspectDisplayedPdf,
    commitBinaryResult,
    restoreOriginal,
    downloadDisplayedPdf,
  };
}
