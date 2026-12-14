<script setup lang="ts">
import {
  computed,
  defineAsyncComponent,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  shallowRef,
  useTemplateRef,
  watch,
} from "vue";
import { useRoute, useRouter } from "vue-router";
import ConfirmDialog from "@/components/shared/ConfirmDialog.vue";
import FileDropOverlay from "@/components/shared/FileDropOverlay.vue";
import { useConfirmDialog } from "@/components/shared/useConfirmDialog";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import { useWorkbenchActions } from "./composables/useWorkbenchActions";
import { toast } from "@/components/ui/toast";
import { triggerPdfDownload } from "@/lib/download";
import { useFileDrop } from "@/lib/fileDrop";
import { loadPdfModule } from "@/lib/pdfjs";
import {
  api,
  editPdf,
  editPdfText,
  errorText,
  mergePdfFiles,
  openCacheDir,
  operatePdfPages,
  RequestError,
  transformPdf,
  type FieldValue,
  type Health,
  type PageCropMargin,
  type PageOperateRequest,
  type PdfTransformOptions,
  type SignaturePlacement,
} from "./api";
import ClipboardPdfPrompt from "./components/ClipboardPdfPrompt.vue";
import WorkbenchEmptyState from "./components/WorkbenchEmptyState.vue";
import WorkbenchLoadingSkeleton from "./components/WorkbenchLoadingSkeleton.vue";
import WorkbenchTopBar from "./components/WorkbenchTopBar.vue";
import {
  useClipboardPdfDetection,
  type ClipboardPdfCandidate,
} from "./composables/useClipboardPdfDetection";
import { useDiscardGuard } from "./composables/useDiscardGuard";
import { usePdfDiagnostics } from "./composables/usePdfDiagnostics";
import { useResizableSidebar } from "./composables/useResizableSidebar";
import { useStreamSync } from "./composables/useStreamSync";
import { useTextEditing } from "./edit/useTextEditing";
import { useWorkbenchSnapshot, type ResetEditingOptions } from "./composables/useWorkbenchSnapshot";
import { useXfaWorkspace } from "./composables/useXfaWorkspace";
import { isSealRect } from "./stream/sealRects";

const Base64Drawer = defineAsyncComponent(() => import("@/features/base64/Base64Drawer.vue"));
const DocumentTransformDialog = defineAsyncComponent(
  () => import("./components/DocumentTransformDialog.vue"),
);
const PageSurgeryDialogs = defineAsyncComponent(
  () => import("./components/PageSurgeryDialogs.vue"),
);
const loadPreview = () => import("./preview/PdfPreview.vue");
const loadSidebar = () => import("./components/WorkbenchDetailSidebar.vue");
const PdfPreview = defineAsyncComponent(loadPreview);
const WorkbenchDetailSidebar = defineAsyncComponent(loadSidebar);

const route = useRoute();
const router = useRouter();
const fileInput = useTemplateRef<HTMLInputElement>("fileInput");
const base64Drawer = useTemplateRef<InstanceType<typeof Base64Drawer>>("base64Drawer");
const pdfPreview = useTemplateRef<InstanceType<typeof PdfPreview>>("pdfPreview");
const detailSidebar = useTemplateRef<InstanceType<typeof WorkbenchDetailSidebar>>("detailSidebar");

const health = shallowRef<Health>();
const draft = ref(new Map<string, FieldValue>());
const fieldErrors = ref(new Map<string, string>());
const active = ref<string | null>(null);
const page = ref(1);
const tab = ref("fields");
const streamSubTab = ref("events");
const diagnosticsSubTab = ref("preflight");
const base64Open = ref(false);
const clipboardPdfCandidate = shallowRef<ClipboardPdfCandidate>();
const textEditOpen = ref(false);
const transformDialogOpen = ref(false);
const cropDialogOpen = ref(false);
const mergeDialogOpen = ref(false);
// 首次打开才加载，之后保持挂载，让 Reka 完成关闭动画和焦点恢复。
const base64Requested = computed<boolean>((opened) => opened || base64Open.value);
const transformRequested = computed<boolean>((opened) => opened || transformDialogOpen.value);
const pageDialogsRequested = computed<boolean>(
  (opened) => opened || cropDialogOpen.value || mergeDialogOpen.value,
);
const cropSelectedPages = ref<number[]>([]);
const recentOpen = ref(false);
const signaturePlacement = shallowRef<SignaturePlacement>();
const lifetime = new AbortController();

const recentShortcutLabel = computed(() => {
  if (typeof navigator === "undefined") return "Ctrl K";
  const platform = `${navigator.platform ?? ""} ${navigator.userAgent ?? ""}`;
  return /mac|iphone|ipad|ipod/i.test(platform) ? "⌘K" : "Ctrl K";
});

const {
  confirmation,
  openConfirm,
  closeConfirm: closeDialog,
  handleCloseAutoFocus: handleConfirmCloseAutoFocus,
} = useConfirmDialog();

const {
  sidebarWidth,
  resizingSidebar,
  startSidebarResize,
  moveSidebarResize,
  endSidebarResize,
  resetSidebarWidth,
  handleSidebarResizeKeydown,
} = useResizableSidebar();

function setBase64Open(open: boolean) {
  base64Open.value = open;
  if (!open && route.query.tool === "base64") {
    const nextQuery = { ...route.query };
    delete nextQuery.tool;
    void router.replace({ query: nextQuery });
  }
}

function setTextEditOpen(open: boolean) {
  if (busy.value || inspecting.value) return;
  if (open && fieldDirty.value) {
    guardWrite(() => {
      draft.value.clear();
      fieldErrors.value.clear();
      xfaWorkspace.resetXfaBindings();
      setTextEditOpen(true);
    });
    return;
  }
  if (open) {
    if (!currentSnapshot.value?.inspected) return;
    if (pdfLayers.activeRevision.value !== null) {
      pdfLayers.selectRevision(null);
    }
    if (base64Open.value) {
      setBase64Open(false);
    }
    textEditOpen.value = true;
    return;
  }
  if (!textEditOpen.value) return;
  if (textEditing.dirty.value) {
    askDiscard("退出页面文本编辑？", "退出后，当前未应用的文本改动将被清空。", () => {
      textEditOpen.value = false;
    });
    return;
  }
  textEditOpen.value = false;
}

function toggleTextEdit() {
  setTextEditOpen(!textEditOpen.value);
}

let resetEditingStateImpl: (options?: ResetEditingOptions) => void = () => undefined;
let askDiscardImpl: (
  title: string,
  description: string,
  accept: () => void,
  cancel?: () => void,
) => void = (_, __, accept) => accept();

const {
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
} = useWorkbenchSnapshot({
  page,
  tab,
  layersPanelActive: computed(() => tab.value === "layers" && !base64Open.value),
  cacheEnabled: computed(() => health.value?.features.cacheEnabled !== false),
  lifetimeSignal: lifetime.signal,
  onResetEditingState: (options) => resetEditingStateImpl(options),
  onCloseBase64: () => setBase64Open(false),
  askDiscard: (title, description, accept) => askDiscardImpl(title, description, accept),
});

const { pendingKind, recovery, downloadRecovery, submitSigning, runWrite } = useWorkbenchActions(
  { busy, inspecting, writeSnapshot, commitBinaryResult },
  lifetime.signal,
  page,
);

const textEditing = useTextEditing(busy);
const inspected = computed(() => displayedSnapshot.value?.inspected);
const dynamicXfa = computed(() => displayedSnapshot.value?.dynamicXfa === true);
const isXfaDocument = computed(
  () => inspected.value?.format === "XFA" || inspected.value?.format === "HYBRID_XFA",
);

const streamSync = useStreamSync({
  currentSnapshot: displayedSnapshot,
  base64Open,
  textEditOpen,
  tab,
  subTab: streamSubTab,
  dynamicXfa,
  page,
});

const diagnostics = usePdfDiagnostics({
  currentSnapshot: displayedSnapshot,
  active: computed(() => tab.value === "diagnostics" && !base64Open.value && !textEditOpen.value),
  subTab: diagnosticsSubTab,
  cosActive: computed(
    () =>
      tab.value === "stream" &&
      streamSubTab.value === "cos" &&
      !base64Open.value &&
      !textEditOpen.value,
  ),
});

function openCosRef(objRef: string) {
  tab.value = "stream";
  streamSubTab.value = "cos";
  diagnostics.focusCosRef(objRef);
}

function openRawCosRef(objRef: string) {
  if (dynamicXfa.value) {
    toast.info("动态 XFA 文档不支持原始 Content Stream 定位。");
    return;
  }
  tab.value = "stream";
  streamSubTab.value = "raw";
  streamSync.focusRawCosRef(objRef);
  if (displayedSnapshot.value?.inspected) {
    void streamSync.loadRawStream(displayedSnapshot.value);
  }
}

const xfaWorkspace = useXfaWorkspace({
  currentSnapshot: displayedSnapshot,
  readOnly: computed(() => revisionPreview.value || draft.value.size > 0 || textEditOpen.value),
  inspected,
  dynamicXfa,
  isXfaDocument,
  health,
  base64Open,
  tab,
  page,
  busy,
  inspecting,
  lifetimeSignal: lifetime.signal,
  stream: {
    data: streamSync.currentStream,
    loading: streamSync.streamLoading,
    error: streamSync.streamError,
    load: streamSync.loadStream,
    bumpScrollToken: streamSync.bumpScrollToken,
  },
  getPreviewLocator: () => pdfPreview.value,
  runWrite,
});

const fieldDirty = computed(
  () => draft.value.size > 0 || xfaWorkspace.xfaBindingDraft.value.size > 0,
);
const dirty = computed(() => fieldDirty.value || textEditing.dirty.value);
const guardBlocked = computed(() => busy.value || inspecting.value);

const { askDiscard, beforeWrite } = useDiscardGuard({
  dirty,
  blocked: guardBlocked,
  openConfirm,
});
askDiscardImpl = askDiscard;

function guardWrite(proceed: () => void) {
  if (revisionPreview.value) return;
  beforeWrite(
    async () => {
      if (textEditing.dirty.value) await applyTextEdits();
      else if (xfaWorkspace.xfaBindingDraft.value.size)
        await xfaWorkspace.applyXfaTemplateBindings(false);
      else await applyEdits();
    },
    () => {
      if (!lifetime.signal.aborted) proceed();
    },
  );
}

const clipboardPdfDetectionEnabled = computed(
  () =>
    !busy.value &&
    !inspecting.value &&
    !dirty.value &&
    !confirmation.value &&
    !clipboardPdfCandidate.value &&
    !base64Open.value &&
    !textEditOpen.value &&
    !transformDialogOpen.value &&
    !cropDialogOpen.value &&
    !mergeDialogOpen.value &&
    !revisionPreview.value,
);

useClipboardPdfDetection({
  enabled: () => clipboardPdfDetectionEnabled.value,
  onDetected: (candidate) => {
    clipboardPdfCandidate.value = candidate;
  },
});

function acceptClipboardPdf(): void {
  const candidate = clipboardPdfCandidate.value;
  if (!candidate) return;
  clipboardPdfCandidate.value = undefined;
  loadLocalPreview({ bytes: candidate.bytes, filename: "clipboard.pdf" });
  inspectDisplayedPdf();
}

function handleClipboardPdfOpen(open: boolean): void {
  if (!open) clipboardPdfCandidate.value = undefined;
}

resetEditingStateImpl = (options?: ResetEditingOptions) => {
  draft.value.clear();
  fieldErrors.value.clear();
  signaturePlacement.value = undefined;
  active.value = null;
  if (!options?.preserveTextEdit) {
    textEditOpen.value = false;
  }
  transformDialogOpen.value = false;
  cropDialogOpen.value = false;
  mergeDialogOpen.value = false;
  textEditing.reset(false);
  streamSync.resetStreamState();
  diagnostics.resetDiagnosticsState();
  xfaWorkspace.resetXfaState();
};

const markers = computed(
  () =>
    inspected.value?.fields.flatMap((field) =>
      field.widgets.map((widget) => ({
        name: field.fullName,
        kind: field.kind,
        pageIndex: widget.pageIndex,
        rect: widget.rect,
      })),
    ) ?? [],
);

const canMockStamp = computed(() =>
  Boolean(
    !revisionPreview.value &&
    health.value?.features.writeEnabled &&
    inspected.value &&
    (inspected.value.format === "ACROFORM" || inspected.value.format === "PLAIN"),
  ),
);
const canPickPlacement = computed(
  () =>
    !revisionPreview.value &&
    (inspected.value?.capabilities.canPlaceSignature === true || canMockStamp.value),
);
const displayedPlacement = computed(() => {
  if (base64Open.value || textEditOpen.value || revisionPreview.value) return undefined;
  // 数据流定位时也保留章位框，便于与定位到的对象区域比对。
  if (tab.value === "stream" && streamSubTab.value !== "cos") return signaturePlacement.value;
  if (tab.value !== "signing") return undefined;
  return canPickPlacement.value ? signaturePlacement.value : undefined;
});
const displayedMarkers = computed(() =>
  streamSync.streamSyncEnabled.value || textEditOpen.value ? [] : markers.value,
);
const sealRegions = computed(
  () => inspected.value?.signatures?.flatMap((item) => item.regions) ?? [],
);
const displayedStreamHighlight = computed(() => {
  if (streamSync.streamSyncEnabled.value) {
    const item = streamSync.activeStreamItem.value;
    if (!item) return undefined;
    return { ...item, isSeal: isSealRect(sealRegions.value, item.pageNumber, item.rect) };
  }
  if (xfaWorkspace.xfaActive.value) return xfaWorkspace.locatedXfa.value?.highlight;
  return undefined;
});
const displayedStreamHover = computed(() =>
  streamSync.streamSyncEnabled.value ? streamSync.hoveredStreamItem.value : undefined,
);

// 利用文件选择和拖入时的等待时间下载模块。文档和 Worker 仍由预览组件按快照创建。
function preloadReader() {
  if (displayedSnapshot.value || base64Open.value) return;
  void Promise.allSettled([loadPdfModule(), loadPreview(), loadSidebar()]);
}

function triggerFilePick() {
  if (busy.value || inspecting.value) return;
  recentOpen.value = false;
  fileInput.value?.click();
}

function handleOpenRecent(sha256: string) {
  recentOpen.value = false;
  openRecentPdf(sha256);
  preloadReader();
}

function handleDeleteRecent(sha256: string) {
  void deleteRecentPdf(sha256);
}

function handleClearRecent() {
  recentOpen.value = false;
  openConfirm({
    title: "清空全部缓存 PDF？",
    description:
      "清空后无法从“最近解析的 PDF”快捷恢复；不会关闭当前已打开的文档，也不会删除本机原文件。",
    confirmText: "清空全部",
    confirmVariant: "destructive",
    accept: () => {
      void clearRecentPdfs();
    },
  });
}

function handleCloseCurrentPdf() {
  recentOpen.value = false;
  closeCurrentPdf();
}

function selectRevision(revision: number | null) {
  if (busy.value || inspecting.value || textEditOpen.value) return;
  pdfLayers.selectRevision(revision);
}

async function handleOpenCacheDir() {
  try {
    await openCacheDir(lifetime.signal);
    toast.success("已在资源管理器中打开缓存目录。");
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      toast.error(errorText(failure));
    }
  }
}

function requestOpenFile(file: File) {
  askDiscard("放弃未应用的修改？", "打开新 PDF 后，当前字段草稿将被清空。", () => {
    void openLocalFile(file);
  });
}

function onFileSelected(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (file) requestOpenFile(file);
}

const { dragging, handlers: dropHandlers } = useFileDrop({
  disabled: () =>
    busy.value ||
    inspecting.value ||
    Boolean(confirmation.value) ||
    (base64Open.value && !base64Drawer.value),
  onFile: (file) => {
    if (base64Open.value) {
      base64Drawer.value?.loadLocalFileForEncode(file);
      return;
    }
    requestOpenFile(file);
  },
  onError: (message) => {
    toast.error(message);
  },
});

watch(dragging, (active) => {
  if (active) preloadReader();
});

function recordChange(name: string, value: FieldValue) {
  if (
    busy.value ||
    inspecting.value ||
    textEditOpen.value ||
    xfaWorkspace.xfaBindingDraft.value.size
  )
    return;
  const field = writeSnapshot.value?.inspected?.fields.find((current) => current.fullName === name);
  if (!field || field.readOnly) return;
  fieldErrors.value.delete(name);
  if (field.value === value) draft.value.delete(name);
  else draft.value.set(name, value);
}

async function selectField(name: string) {
  const snapshot = displayedSnapshot.value;
  if (!snapshot?.inspected) return;
  if (textEditOpen.value && textEditing.dirty.value) return;
  if (textEditOpen.value) textEditOpen.value = false;
  active.value = name;
  setBase64Open(false);
  tab.value = "fields";
  const index = snapshot.inspected.fields.findIndex((field) => field.fullName === name);
  await nextTick();
  if (active.value !== name || index < 0 || displayedSnapshot.value?.key !== snapshot.key) return;
  detailSidebar.value?.focusField(index);
}

function locateField(name: string, targetPage: number) {
  active.value = name;
  page.value = targetPage;
}

function locateSignature(name: string, targetPage: number) {
  const maxPage = Math.max(
    1,
    displayedSnapshot.value?.pageCount ?? inspected.value?.pageCount ?? 1,
  );
  active.value = name;
  page.value = Math.min(Math.max(1, targetPage), maxPage);
}

async function applyEdits() {
  const snapshot = writeSnapshot.value;
  if (!snapshot?.inspected?.editable || !fieldDirty.value || busy.value || inspecting.value) {
    return;
  }
  if (draft.value.size > 100) {
    toast.error("单次应用最多可修改 100 个字段。");
    return;
  }

  fieldErrors.value.clear();
  await runWrite(
    snapshot,
    "EDITED",
    () =>
      editPdf(
        snapshot.bytes,
        snapshot.filename,
        [...draft.value].map(([fullName, value]) => ({ fullName, value })),
        lifetime.signal,
        snapshot.cacheKey,
      ),
    (edited, updated) => {
      const hitSuffix = edited.cacheHit || updated.cacheHit ? "（已读取服务端缓存）" : "";
      toast.success(`字段修改已回写并重新校验，可直接预览或下载${hitSuffix}。`);
    },
    (failure) => {
      if (failure instanceof RequestError) {
        for (const item of failure.problem.errors ?? [])
          fieldErrors.value.set(item.fullName, item.code);
      }
    },
  );
}

async function applyTextEdits(downloadAfter = false) {
  const snapshot = writeSnapshot.value;
  if (!snapshot?.inspected || !textEditing.dirty.value) return;
  const entries = textEditing.payloadEntries();
  textEditing.markError(null);
  await runWrite(
    snapshot,
    "EDITED",
    () =>
      editPdfText(
        snapshot.bytes,
        snapshot.filename,
        entries.map((entry) => entry.change),
        lifetime.signal,
        snapshot.cacheKey,
      ),
    (result, updated) => {
      if (downloadAfter) {
        triggerPdfDownload(result.bytes, result.filename);
      }
      const notes: string[] = [];
      if (result.erased > 0) notes.push(`已改写 ${result.erased} 段原文`);
      if (result.added > 0) notes.push(`新增 ${result.added} 段文本`);
      if (result.covered > 0) notes.push(`${result.covered} 段回退为矩形覆盖`);
      if (result.fontFallback) notes.push("部分文字使用了替代字体");
      if (notes.length === 0) notes.push("已应用文本改动");
      const hitSuffix = result.cacheHit || updated.cacheHit ? "（已读取服务端缓存）" : "";
      const actionSuffix = downloadAfter ? "新 PDF 已下载" : "新 PDF 已载入预览，可继续微调";
      toast.success(`${notes.join(" · ")}，${actionSuffix}${hitSuffix}。`);
    },
    (failure) => {
      if (
        failure instanceof RequestError &&
        failure.problem.code === "AMBIGUOUS_TEXT_BLOCK" &&
        typeof failure.problem.editIndex === "number"
      ) {
        const target = entries[failure.problem.editIndex];
        if (target) {
          textEditing.markError(target.key);
          textEditing.select(target.key);
          page.value = Math.max(1, target.change.pageIndex + 1);
        }
      }
    },
    { preserveTextEdit: !downloadAfter },
  );
}

function handleTransformSubmit(options: PdfTransformOptions) {
  const snapshot = writeSnapshot.value;
  if (!snapshot?.inspected) return;
  return runWrite(
    snapshot,
    "EDITED",
    () =>
      transformPdf(snapshot.bytes, snapshot.filename, options, lifetime.signal, snapshot.cacheKey),
    () => {
      const actionLabel = options.flattenForm ? "展平与重写" : "清洗净化";
      toast.success(`已完成文档${actionLabel}，新 PDF 已载入工作台。`);
    },
  );
}

function operatePages(request: PageOperateRequest) {
  const snapshot = writeSnapshot.value;
  if (!snapshot?.inspected) return;
  return runWrite(
    snapshot,
    "EDITED",
    () =>
      operatePdfPages(
        snapshot.bytes,
        snapshot.filename,
        request,
        lifetime.signal,
        snapshot.cacheKey,
      ),
    (operated) => {
      page.value = 1;
      toast.success(`页面手术已完成（共 ${operated.pageCount} 页），已载入工作台。`);
    },
  );
}

function handleOperatePages(request: PageOperateRequest) {
  guardWrite(() => operatePages(request));
}

function handleOpenCrop(selected: number[]) {
  guardWrite(() => {
    cropSelectedPages.value = selected;
    cropDialogOpen.value = true;
  });
}

function handleSubmitCrop(crop: PageCropMargin) {
  void operatePages({ crop });
}

function handleSubmitMerge(files: Array<{ filename: string; bytes: Uint8Array }>) {
  const snapshot = writeSnapshot.value;
  if (!snapshot?.inspected) return;
  return runWrite(
    snapshot,
    "EDITED",
    () => mergePdfFiles(files, lifetime.signal),
    (merged) => {
      page.value = 1;
      toast.success(`已合并 ${files.length} 份 PDF（共 ${merged.pageCount} 页），新样本已载入。`);
    },
  );
}

watch(
  () => route.query.tool,
  (tool) => {
    if (tool === "base64") {
      setBase64Open(true);
    }
  },
  { immediate: true },
);

watch([tab, base64Open], () => {
  streamSync.hoveredStreamItem.value = undefined;
});

watch([textEditOpen, () => currentSnapshot.value?.key], ([open]) => {
  textEditing.setEnabled(open && Boolean(currentSnapshot.value?.inspected));
});

watch(
  () => displayedSnapshot.value?.key,
  () => {
    active.value = null;
    streamSubTab.value = "events";
    streamSync.resetStreamState();
    xfaWorkspace.resetXfaLocation();
  },
);

watch(
  [streamSync.streamSyncEnabled, () => inspected.value, () => displayedSnapshot.value?.key],
  ([enabled]) => {
    if (!enabled) {
      if (dynamicXfa.value) streamSync.cancelStreamRequest();
      return;
    }
    const snapshot = displayedSnapshot.value;
    if (snapshot?.inspected) {
      void streamSync.loadStream(snapshot);
    }
  },
);

watch([xfaWorkspace.xfaActive, () => displayedSnapshot.value?.key], ([enabled]) => {
  if (!enabled) return;
  const snapshot = displayedSnapshot.value;
  if (snapshot?.inspected) {
    void xfaWorkspace.loadXfa(snapshot);
  }
});

watch(recentOpen, (open) => {
  if (open) {
    void loadRecentPdfs();
  }
});

watch(
  () => recentPdfs.value.length,
  (length) => {
    if (length === 0 && recentOpen.value) {
      recentOpen.value = false;
    }
  },
);

function isEditableShortcutTarget(target: EventTarget | null): boolean {
  if (!(target instanceof Element)) return false;
  if (target.closest(".monaco-editor")) return true;
  if (target.closest("input, textarea, select, [contenteditable]")) return true;
  return (target as HTMLElement).isContentEditable;
}

function handleGlobalKeydown(event: KeyboardEvent) {
  if (event.isComposing || event.defaultPrevented) return;
  if (!(event.metaKey || event.ctrlKey) || event.altKey || event.shiftKey) return;
  if (event.key.toLowerCase() !== "k") return;
  if (
    busy.value ||
    inspecting.value ||
    Boolean(confirmation.value) ||
    recentPdfs.value.length === 0
  ) {
    return;
  }
  if (!recentOpen.value && isEditableShortcutTarget(event.target)) {
    return;
  }
  event.preventDefault();
  recentOpen.value = !recentOpen.value;
}

onMounted(async () => {
  window.addEventListener("keydown", handleGlobalKeydown);
  void loadRecentPdfs();
  try {
    health.value = await api<Health>("/system/health", { signal: lifetime.signal });
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      toast.error(errorText(failure));
    }
  }
});

onBeforeUnmount(() => {
  window.removeEventListener("keydown", handleGlobalKeydown);
  lifetime.abort();
});
</script>

<template>
  <div
    class="relative flex h-dvh w-full flex-col bg-background text-foreground"
    :class="{ 'select-none': resizingSidebar }"
    v-on="dropHandlers"
  >
    <FileDropOverlay
      :visible="dragging"
      :title="
        base64Open
          ? '松开鼠标以本地预览并编码为 Base64'
          : currentSnapshot
            ? '松开鼠标以打开新的 PDF 文件'
            : '松开鼠标以载入本地 PDF 文件'
      "
      :description="
        base64Open
          ? '仅在浏览器本地处理（不上传服务端），单个 PDF 上限 8 MiB'
          : '单个 PDF 文件，上限 25 MiB'
      "
    />

    <input
      ref="fileInput"
      type="file"
      accept="application/pdf,.pdf"
      class="sr-only"
      @click="preloadReader"
      @change="onFileSelected"
    />

    <WorkbenchTopBar
      :snapshot="displayedSnapshot"
      :current-sha256="currentSnapshot?.inspected?.sha256"
      :source-inspected="Boolean(currentSnapshot?.inspected)"
      :fallback-format="currentSnapshot?.inspected?.format"
      :health="health"
      :base64-open="base64Open"
      :text-edit-open="textEditOpen"
      :text-edit-count="textEditing.changeCount.value"
      :busy="busy"
      :inspecting="inspecting"
      :can-restore-original="canRestoreOriginal"
      :recent-pdfs="recentPdfs"
      :deleting-cache-keys="deletingCacheKeys"
      :clearing-cache="clearingCache"
      :recent-open="recentOpen"
      :recent-shortcut-label="recentShortcutLabel"
      @toggle-base64="setBase64Open(!base64Open)"
      @toggle-text-edit="toggleTextEdit"
      @open-transform="guardWrite(() => (transformDialogOpen = true))"
      @open-cache-dir="handleOpenCacheDir"
      @pick-file="triggerFilePick"
      @inspect="inspectDisplayedPdf"
      @restore="restoreOriginal"
      @download="downloadDisplayedPdf"
      @close="handleCloseCurrentPdf"
      @update:recent-open="recentOpen = $event"
      @open-recent="handleOpenRecent"
      @delete-recent="handleDeleteRecent"
      @clear-recent="handleClearRecent"
    />

    <InfoNotice
      v-if="recovery"
      tone="warn"
      variant="banner"
      title="签章结果已返回，工作台重新解析失败"
      :description="recovery.filename"
    >
      <template #trailing>
        <Button size="sm" variant="outline" @click="downloadRecovery">下载结果</Button>
        <Button size="sm" variant="ghost" @click="recovery = undefined">放弃结果</Button>
      </template>
    </InfoNotice>

    <main
      class="min-h-0 flex-1 max-[961px]:overflow-y-auto"
      :class="{ 'overflow-y-auto': !currentSnapshot }"
    >
      <div
        v-if="currentSnapshot && displayedSnapshot"
        class="reading-layout"
        :style="{ '--sidebar-width': `${sidebarWidth}px` }"
      >
        <PdfPreview
          ref="pdfPreview"
          :inert="busy && textEditOpen"
          :snapshot-key="displayedSnapshot.key"
          :bytes="displayedSnapshot.bytes"
          :filename="displayedSnapshot.filename"
          :page-number="page"
          :page-count="displayedSnapshot.pageCount"
          :pdf-format="inspected?.format"
          :version-info="inspected?.versionInfo"
          :inspected-result="inspected"
          :inspected="Boolean(inspected)"
          :has-signature="inspected?.hasSignature === true"
          :editable="!revisionPreview && inspected?.editable === true"
          :markers="displayedMarkers"
          :active-field="active"
          :placement="displayedPlacement"
          :placement-enabled="
            !base64Open &&
            !textEditOpen &&
            tab === 'signing' &&
            canPickPlacement &&
            !busy &&
            !inspecting &&
            !dirty
          "
          :stream-highlight="displayedStreamHighlight"
          :stream-hover="displayedStreamHover"
          :stream-pages="streamSync.currentStream.value?.pages"
          :stream-loading="streamSync.streamLoading.value"
          :stream-sync-enabled="streamSync.streamSyncEnabled.value"
          :stream-scroll-token="streamSync.streamScrollToken.value"
          :stream-flash-token="streamSync.streamFlashToken.value"
          :xfa-target="
            xfaWorkspace.xfaActive.value ? xfaWorkspace.locatedXfa.value?.field : undefined
          "
          :text-edit="textEditing"
          :active-revision-layer="pdfLayers.activeRevisionLayer.value"
          :ocg-visibility="pdfLayers.ocgVisibility.value"
          :page-surgery-enabled="
            !revisionPreview &&
            health?.features.writeEnabled === true &&
            Boolean(inspected) &&
            !inspected?.hasSignature &&
            !isXfaDocument
          "
          :busy="busy || inspecting"
          @loaded="handlePreviewLoaded"
          @placement="signaturePlacement = $event"
          @page="page = $event"
          @field="selectField"
          @stream-hover="streamSync.handleHoverStreamEvent"
          @stream-select="streamSync.handlePreviewSelectStreamEvent"
          @xfa-select="xfaWorkspace.handleCanvasXfaSelect"
          @exit-revision-preview="selectRevision(null)"
          @download-revision="pdfLayers.downloadRevision($event)"
          @copy-revision-base64="pdfLayers.copyRevisionBase64($event)"
          @xray-need-stream="
            displayedSnapshot?.inspected && streamSync.loadStream(displayedSnapshot)
          "
          @operate-pages="handleOperatePages"
          @open-crop="handleOpenCrop"
          @open-merge="guardWrite(() => (mergeDialogOpen = true))"
        />

        <WorkbenchDetailSidebar
          ref="detailSidebar"
          :snapshot="displayedSnapshot"
          :document-snapshot="currentSnapshot"
          :read-only="revisionPreview"
          :revision-inspect-error="pdfLayers.revisionInspectError.value"
          :health="health"
          :tab="tab"
          :text-edit-open="textEditOpen"
          :page="page"
          :busy="busy"
          :inspecting="inspecting"
          :dirty="dirty"
          :is-xfa-document="isXfaDocument"
          :dynamic-xfa="dynamicXfa"
          :can-mock-stamp="canMockStamp"
          :signature-placement="canPickPlacement ? signaturePlacement : undefined"
          :sidebar-width="sidebarWidth"
          :resizing-sidebar="resizingSidebar"
          :draft="draft"
          :active-field="active"
          :field-errors="fieldErrors"
          :current-xfa="xfaWorkspace.currentXfa.value"
          :xfa-loading="xfaWorkspace.xfaLoading.value"
          :xfa-error="xfaWorkspace.xfaError.value"
          :can-edit-xfa-template="xfaWorkspace.canEditXfaTemplate.value"
          :xfa-edit-disabled-reason="xfaWorkspace.xfaEditDisabledReason.value"
          :xfa-binding-draft="xfaWorkspace.xfaBindingDraft.value"
          :selected-template-node-path="xfaWorkspace.selectedTemplateNodePath.value"
          :locating-xfa-path="xfaWorkspace.locatingXfaPath.value"
          :located-xfa="xfaWorkspace.locatedXfa.value"
          :stream-sub-tab="streamSubTab"
          :current-stream="streamSync.currentStream.value"
          :stream-loading="streamSync.streamLoading.value"
          :stream-error="streamSync.streamError.value"
          :current-raw-stream="streamSync.currentRawStream.value"
          :raw-stream-loading="streamSync.rawStreamLoading.value"
          :raw-stream-error="streamSync.rawStreamError.value"
          :active-stream-key="streamSync.activeStreamItem.value?.key ?? null"
          :hovered-stream-key="streamSync.hoveredStreamItem.value?.key ?? null"
          :stream-reveal-token="streamSync.streamRevealToken.value"
          :stream-keyword="streamSync.streamKeyword.value"
          :active-raw-cos-target="streamSync.activeRawCosTarget.value"
          :current-layers="pdfLayers.currentLayers.value"
          :layers-loading="pdfLayers.layersLoading.value"
          :layers-error="pdfLayers.layersError.value"
          :active-revision="pdfLayers.activeRevision.value"
          :ocg-visibility="pdfLayers.ocgVisibility.value"
          :ocg-layers="pdfLayers.ocgLayers.value"
          :ocg-error="pdfLayers.ocgError.value"
          :text-editing="textEditing"
          :diagnostics-sub-tab="diagnosticsSubTab"
          :preflight="diagnostics.preflight.value"
          :preflight-loading="diagnostics.preflightLoading.value"
          :preflight-error="diagnostics.preflightError.value"
          :resources="diagnostics.resources.value"
          :resources-loading="diagnostics.resourcesLoading.value"
          :resources-error="diagnostics.resourcesError.value"
          :cos-root="diagnostics.cosRoot.value"
          :cos-root-loading="diagnostics.cosRootLoading.value"
          :cos-root-error="diagnostics.cosRootError.value"
          :cos-nodes="diagnostics.cosNodes.value"
          :cos-loading-refs="diagnostics.cosLoadingRefs.value"
          :cos-errors="diagnostics.cosErrors.value"
          :active-cos-target="diagnostics.activeCosTarget.value"
          @update:tab="tab = $event"
          @update:stream-sub-tab="streamSubTab = $event"
          @update:diagnostics-sub-tab="diagnosticsSubTab = $event"
          @diagnostics-retry-preflight="diagnostics.retryPreflight"
          @diagnostics-retry-resources="diagnostics.retryResources"
          @stream-retry-cos-root="diagnostics.retryCosRoot"
          @stream-load-cos-node="diagnostics.loadCosNode"
          @open-cos-ref="openCosRef"
          @open-raw-cos-ref="openRawCosRef"
          @diagnostics-locate-field="selectField"
          @update:page="page = $event"
          :pending-kind="pendingKind"
          @update:stream-keyword="streamSync.streamKeyword.value = $event"
          @sidebar-pointerdown="startSidebarResize"
          @sidebar-pointermove="moveSidebarResize"
          @sidebar-pointerup="endSidebarResize"
          @sidebar-dblclick="resetSidebarWidth"
          @sidebar-keydown="handleSidebarResizeKeydown"
          @inspect="inspectDisplayedPdf"
          @open-base64="setBase64Open(true)"
          @field-change="recordChange"
          @field-locate="locateField"
          @field-save="applyEdits"
          @xfa-retry="xfaWorkspace.retryXfa"
          @xfa-locate="xfaWorkspace.locateXfa"
          @xfa-locate-template="xfaWorkspace.locateTemplateField"
          @xfa-select-template="xfaWorkspace.selectedTemplateNodePath.value = $event"
          @xfa-update-binding="xfaWorkspace.updateXfaBinding"
          @xfa-reset-bindings="xfaWorkspace.resetXfaBindings"
          @xfa-apply-bindings="xfaWorkspace.applyXfaTemplateBindings"
          @submit-signing="!dirty && submitSigning($event)"
          @signature-locate="locateSignature"
          @stream-retry="streamSync.retryStream"
          @stream-raw-request="
            displayedSnapshot?.inspected && streamSync.loadRawStream(displayedSnapshot)
          "
          @stream-raw-retry="streamSync.retryRawStream"
          @text-edit-apply="applyTextEdits($event)"
          @text-edit-clear="textEditing.reset(true)"
          @close-text-edit="setTextEditOpen(false)"
          @stream-select="streamSync.handleSelectStreamEvent"
          @stream-hover="streamSync.handleHoverStreamEvent"
          @layers-retry="pdfLayers.retryLayers"
          @layers-select-revision="selectRevision"
          @layers-download-revision="pdfLayers.downloadRevision"
          @layers-copy-revision-base64="pdfLayers.copyRevisionBase64"
          @layers-toggle-ocg="pdfLayers.toggleOcgLayer"
          @layers-solo-ocg="pdfLayers.soloOcgLayer"
          @layers-reset-ocg="pdfLayers.resetOcgLayers"
          @layers-retry-ocg="pdfLayers.retryOcg"
        />
      </div>

      <WorkbenchLoadingSkeleton v-else-if="inspecting" />
      <WorkbenchEmptyState
        v-else
        :health="health"
        :disabled="busy || inspecting"
        :recent-pdfs="recentPdfs"
        :deleting-cache-keys="deletingCacheKeys"
        :clearing-cache="clearingCache"
        :shortcut-label="recentShortcutLabel"
        @pick-file="triggerFilePick"
        @open-base64="setBase64Open(true)"
        @open-recent="handleOpenRecent"
        @delete-recent="handleDeleteRecent"
        @clear-recent="handleClearRecent"
      />
    </main>

    <Base64Drawer
      v-if="base64Requested"
      ref="base64Drawer"
      :open="base64Open"
      :filename="displayedSnapshot?.filename"
      :bytes="displayedSnapshot?.bytes"
      :inspected="Boolean(inspected)"
      :busy="busy || inspecting || pdfLayers.revisionInspectLoading.value"
      :confirm-replace="askDiscard"
      @close="setBase64Open(false)"
      @loaded-local="loadLocalPreview"
      @inspect="inspectDisplayedPdf"
      @download="downloadDisplayedPdf"
    />

    <ClipboardPdfPrompt
      :open="Boolean(clipboardPdfCandidate)"
      :size="clipboardPdfCandidate?.size ?? 0"
      @update:open="handleClipboardPdfOpen"
      @accept="acceptClipboardPdf"
    />

    <ConfirmDialog
      :state="confirmation"
      @resolve="closeDialog"
      @close-auto-focus="handleConfirmCloseAutoFocus"
    />

    <DocumentTransformDialog
      v-if="transformRequested"
      v-model:open="transformDialogOpen"
      :inspected="inspected"
      :busy="busy || inspecting"
      @submit="handleTransformSubmit"
    />

    <PageSurgeryDialogs
      v-if="pageDialogsRequested"
      :snapshot-key="displayedSnapshot?.key"
      v-model:crop-open="cropDialogOpen"
      v-model:merge-open="mergeDialogOpen"
      :selected-pages="cropSelectedPages"
      :page-count="displayedSnapshot?.pageCount ?? 0"
      :current-filename="displayedSnapshot?.filename"
      :current-bytes="displayedSnapshot?.bytes"
      :busy="busy || inspecting"
      @submit-crop="handleSubmitCrop"
      @submit-merge="handleSubmitMerge"
    />
  </div>
</template>

<style scoped>
/* 右列定宽：避免滚动条显隐或内容高度变化导致列宽浮动，
   进而连带 TabsList 宽度、flex-1 trigger 宽度与 TabsIndicator 测量值重排。 */
.reading-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) clamp(
      320px,
      var(--sidebar-width, 416px),
      max(320px, calc(100vw - 360px))
    );
  height: 100%;
  min-height: 0;
}

@media (width < 961px) {
  .reading-layout {
    grid-template-columns: minmax(0, 1fr);
    height: auto;
  }
}
</style>
