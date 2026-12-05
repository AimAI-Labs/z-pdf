<script setup lang="ts">
import {
  ArrowLeftRight,
  Code2,
  Download,
  FileSearch,
  FileText,
  LayoutGrid,
  RotateCcw,
  SlidersHorizontal,
  Stamp,
  Upload,
} from "@lucide/vue";
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  shallowRef,
  useTemplateRef,
  watch,
} from "vue";
import { onBeforeRouteLeave, RouterLink, useRoute, useRouter } from "vue-router";
import ThemeToggle from "@/components/ThemeToggle.vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogTitle,
} from "@/components/ui/alert-dialog";
import { Button } from "@/components/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import Base64Drawer from "@/features/base64/Base64Drawer.vue";
import { useFileDrop } from "@/lib/fileDrop";
import FieldEditor from "./FieldEditor.vue";
import PdfPreview from "./PdfPreview.vue";
import SigningPanel from "./SigningPanel.vue";
import StreamInspector from "./StreamInspector.vue";
import XfaInspector from "./XfaInspector.vue";
import { findStaticXfaField, type XfaPageField } from "./xfaLocate";
import {
  api,
  editPdf,
  editPdfXfaTemplate,
  errorText,
  inspectPdf,
  inspectPdfStream,
  inspectPdfXfa,
  RequestError,
  type BinaryPdfResult,
  type FieldValue,
  type Health,
  type InspectResult,
  type MockStampResult,
  type PdfStreamResult,
  type PdfXfaResult,
  type XfaBindingChange,
  type XfaEntry,
  type XfaTemplateField,
  type SignaturePlacement,
  type StreamHighlight,
} from "./api";
import { streamEventKey } from "./streamSearch";

type SnapshotKind = "LOCAL_PREVIEW" | "ORIGINAL" | "EDITED" | "SIGNED" | "MOCK_STAMPED";

interface PdfSnapshot {
  key: string;
  filename: string;
  bytes: Uint8Array;
  pageCount?: number;
  dynamicXfa?: boolean;
  inspected?: InspectResult;
  kind: SnapshotKind;
}

const MAX_BYTES = 25 * 1024 * 1024;
const SIDEBAR_STORAGE_KEY = "zpdf.workbench.sidebarWidth";
const DEFAULT_SIDEBAR_WIDTH = 416;
const MIN_SIDEBAR_WIDTH = 320;
const MAX_SIDEBAR_WIDTH = 760;

function clampSidebarWidth(raw: number) {
  if (!Number.isFinite(raw)) return DEFAULT_SIDEBAR_WIDTH;
  const maxAllowed =
    typeof window === "undefined"
      ? MAX_SIDEBAR_WIDTH
      : Math.max(
          MIN_SIDEBAR_WIDTH,
          Math.min(MAX_SIDEBAR_WIDTH, Math.floor(window.innerWidth - 360)),
        );
  return Math.round(Math.min(maxAllowed, Math.max(MIN_SIDEBAR_WIDTH, raw)));
}

function readStoredSidebarWidth() {
  if (typeof window === "undefined") return DEFAULT_SIDEBAR_WIDTH;
  try {
    const raw = window.localStorage.getItem(SIDEBAR_STORAGE_KEY);
    if (!raw) return DEFAULT_SIDEBAR_WIDTH;
    const parsed = Number(raw);
    return Number.isFinite(parsed) ? clampSidebarWidth(parsed) : DEFAULT_SIDEBAR_WIDTH;
  } catch {
    return DEFAULT_SIDEBAR_WIDTH;
  }
}

function persistSidebarWidth(width: number) {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(SIDEBAR_STORAGE_KEY, String(Math.round(width)));
  } catch {
    // 隐私模式下忽略写入失败。
  }
}

const route = useRoute();
const router = useRouter();
const fileInput = useTemplateRef<HTMLInputElement>("fileInput");
const base64Drawer = useTemplateRef<InstanceType<typeof Base64Drawer>>("base64Drawer");
const pdfPreview = useTemplateRef<InstanceType<typeof PdfPreview>>("pdfPreview");

const health = shallowRef<Health>();
const originalSnapshot = shallowRef<PdfSnapshot>();
const currentSnapshot = shallowRef<PdfSnapshot>();
const draft = ref(new Map<string, FieldValue>());
const xfaBindingDraft = ref(new Map<string, XfaBindingChange>());
const selectedTemplateNodePath = ref<string | null>(null);
const fieldErrors = ref(new Map<string, string>());
const active = ref<string | null>(null);
const page = ref(1);
const tab = ref("fields");
const base64Open = ref(false);
const sidebarWidth = ref(readStoredSidebarWidth());
const resizingSidebar = ref(false);
let sidebarDrag: { pointerId: number; startX: number; startWidth: number } | null = null;
const busy = ref(false);
const inspecting = ref(false);
const signaturePlacement = shallowRef<SignaturePlacement>();
const streamCache = shallowRef<{ snapshotKey: string; data: PdfStreamResult }>();
const streamLoading = ref(false);
const streamError = ref("");
const streamKeyword = ref("");
const xfaCache = shallowRef<{ snapshotKey: string; data: PdfXfaResult }>();
const xfaLoading = ref(false);
const xfaError = ref("");
const locatingXfaPath = ref<string>();
const locatedXfa = shallowRef<{
  path: string;
  page: number;
  field?: XfaPageField & { token: number };
  highlight?: StreamHighlight;
}>();
let xfaLocateToken = 0;
const activeStreamItem = shallowRef<StreamHighlight & { key: string }>();
const hoveredStreamItem = shallowRef<StreamHighlight & { key: string }>();
const streamRevealToken = ref(0);
const streamScrollToken = ref(0);
const streamFlashToken = ref(0);
const confirmation = shallowRef<{
  title: string;
  description: string;
  accept: () => void;
  cancel?: () => void;
}>();
let returnFocus: HTMLElement | null = null;
let inspectRequest: AbortController | undefined;
let streamRequest: AbortController | undefined;
let streamRequestKey: string | undefined;
let xfaRequest: AbortController | undefined;
let xfaRequestKey: string | undefined;
let snapshotSeq = 0;
const lifetime = new AbortController();

const inspected = computed(() => currentSnapshot.value?.inspected);
const dynamicXfa = computed(() => currentSnapshot.value?.dynamicXfa === true);
const isXfaDocument = computed(
  () => inspected.value?.format === "XFA" || inspected.value?.format === "HYBRID_XFA",
);
const markers = computed(
  () =>
    inspected.value?.fields.flatMap((field) =>
      field.widgets.map((widget) => ({
        name: field.fullName,
        pageIndex: widget.pageIndex,
        rect: widget.rect,
      })),
    ) ?? [],
);
const dirty = computed(() => draft.value.size > 0 || xfaBindingDraft.value.size > 0);
const canRestoreOriginal = computed(
  () =>
    Boolean(originalSnapshot.value) &&
    Boolean(currentSnapshot.value) &&
    currentSnapshot.value?.key !== originalSnapshot.value?.key,
);
const supportsPlacement = computed(() => inspected.value?.capabilities.canPlaceSignature === true);
const canMockStamp = computed(() =>
  Boolean(
    health.value?.features.writeEnabled &&
    inspected.value &&
    (inspected.value.format === "ACROFORM" || inspected.value.format === "PLAIN"),
  ),
);
const canPickPlacement = computed(() => supportsPlacement.value || canMockStamp.value);
const displayedPlacement = computed(() => {
  if (base64Open.value || tab.value !== "signing") return undefined;
  return canPickPlacement.value ? signaturePlacement.value : undefined;
});
const currentStream = computed(() => {
  const key = currentSnapshot.value?.key;
  const cached = streamCache.value;
  return key && cached?.snapshotKey === key ? cached.data : undefined;
});
const currentXfa = computed(() => {
  const key = currentSnapshot.value?.key;
  const cached = xfaCache.value;
  return key && cached?.snapshotKey === key ? cached.data : undefined;
});
const xfaActive = computed(
  () => !base64Open.value && tab.value === "fields" && isXfaDocument.value,
);
const canEditXfaTemplate = computed(() =>
  Boolean(
    health.value?.features.writeEnabled &&
    inspected.value &&
    !inspected.value.hasSignature &&
    currentXfa.value?.templateEditable,
  ),
);
const xfaEditDisabledReason = computed(() => {
  if (!health.value?.features.writeEnabled) {
    return "当前环境已关闭写入，仅支持查看绑定与导出未修改的原模板。";
  }
  if (inspected.value?.hasSignature) {
    return "文档包含数字签名，XFA 模板绑定为只读。";
  }
  if (currentXfa.value && !currentXfa.value.templateEditable) {
    return "当前 XFA 模板分包不完整或无法直接写回，仅支持查看。";
  }
  return "";
});
const streamSyncEnabled = computed(
  () => !base64Open.value && tab.value === "stream" && !dynamicXfa.value,
);
const displayedMarkers = computed(() => (streamSyncEnabled.value ? [] : markers.value));
const displayedStreamHighlight = computed(() => {
  if (streamSyncEnabled.value) return activeStreamItem.value;
  if (xfaActive.value) return locatedXfa.value?.highlight;
});
const displayedStreamHover = computed(() => {
  if (!streamSyncEnabled.value) return undefined;
  return hoveredStreamItem.value;
});

function formatBytes(bytes: number) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MiB`;
}

function nextSnapshotKey(tag: string) {
  snapshotSeq += 1;
  return `${snapshotSeq}-${tag}`;
}

function setBase64Open(open: boolean) {
  base64Open.value = open;
  if (!open && route.query.tool === "base64") {
    const nextQuery = { ...route.query };
    delete nextQuery.tool;
    void router.replace({ query: nextQuery });
  }
}

function askDiscard(title: string, description: string, accept: () => void, cancel?: () => void) {
  if (!dirty.value) {
    accept();
    return;
  }
  returnFocus =
    window.document.activeElement instanceof HTMLElement ? window.document.activeElement : null;
  confirmation.value = { title, description, accept, cancel };
}

function closeDialog(accept: boolean) {
  const action = confirmation.value;
  confirmation.value = undefined;
  if (accept) action?.accept();
  else action?.cancel?.();
}

function cancelStreamRequest() {
  streamRequest?.abort();
  streamRequest = undefined;
  streamRequestKey = undefined;
  streamLoading.value = false;
}

function cancelXfaRequest() {
  xfaRequest?.abort();
  xfaRequest = undefined;
  xfaRequestKey = undefined;
  xfaLoading.value = false;
}

function resetEditingState() {
  draft.value.clear();
  xfaBindingDraft.value.clear();
  selectedTemplateNodePath.value = null;
  fieldErrors.value.clear();
  signaturePlacement.value = undefined;
  active.value = null;
  activeStreamItem.value = undefined;
  hoveredStreamItem.value = undefined;
  streamError.value = "";
  xfaError.value = "";
  xfaLocateToken++;
  locatingXfaPath.value = undefined;
  locatedXfa.value = undefined;
  cancelStreamRequest();
  cancelXfaRequest();
  if (streamCache.value?.snapshotKey !== currentSnapshot.value?.key) {
    streamCache.value = undefined;
    streamKeyword.value = "";
  }
  if (xfaCache.value?.snapshotKey !== currentSnapshot.value?.key) {
    xfaCache.value = undefined;
  }
}

async function loadXfa(snapshot: PdfSnapshot, force = false) {
  if (!snapshot.inspected) return;
  if (!force && xfaCache.value?.snapshotKey === snapshot.key) return;
  if (!force && xfaLoading.value && xfaRequestKey === snapshot.key) return;

  cancelXfaRequest();
  const request = new AbortController();
  xfaRequest = request;
  xfaRequestKey = snapshot.key;
  xfaLoading.value = true;
  xfaError.value = "";

  try {
    const data = await inspectPdfXfa(snapshot.bytes, snapshot.filename, request.signal);
    if (request.signal.aborted || currentSnapshot.value?.key !== snapshot.key) return;
    xfaCache.value = { snapshotKey: snapshot.key, data };
  } catch (failure) {
    if (request.signal.aborted || currentSnapshot.value?.key !== snapshot.key) return;
    xfaError.value = errorText(failure);
  } finally {
    if (xfaRequest === request) {
      xfaRequest = undefined;
      xfaRequestKey = undefined;
      xfaLoading.value = false;
    }
  }
}

function retryXfa() {
  const snapshot = currentSnapshot.value;
  if (snapshot?.inspected) {
    void loadXfa(snapshot, true);
  }
}

async function locateXfa(entry: XfaEntry) {
  const snapshot = currentSnapshot.value;
  if (!snapshot || locatingXfaPath.value === entry.path) return;
  const token = ++xfaLocateToken;
  locatingXfaPath.value = entry.path;
  locatedXfa.value = undefined;
  const isCurrent = () =>
    token === xfaLocateToken &&
    currentSnapshot.value?.key === snapshot.key &&
    xfaActive.value &&
    !lifetime.signal.aborted;
  try {
    let field: XfaPageField | undefined;
    let highlight: StreamHighlight | undefined;
    if (dynamicXfa.value) {
      field = await pdfPreview.value?.locateXfaField(entry, snapshot.key, isCurrent);
    } else {
      if (!currentStream.value) await loadStream(snapshot, streamLoading.value);
      if (!isCurrent()) return;
      if (!currentStream.value && streamError.value) {
        toast.error("读取页面数据流失败，请重试。");
        return;
      }
      highlight = findStaticXfaField(currentStream.value?.pages ?? [], entry, currentXfa.value);
    }
    if (!isCurrent()) return;
    const targetPage = field?.pageNumber ?? highlight?.pageNumber;
    if (!targetPage) {
      toast.info("页面中没有可唯一定位的对应控件或文字。");
      return;
    }
    locatedXfa.value = {
      path: entry.path,
      page: targetPage,
      highlight,
      field: field && { ...field, token },
    };
    page.value = targetPage;
    if (highlight) streamScrollToken.value++;
  } catch {
    if (isCurrent()) toast.error("读取页面位置失败，请重试。");
  } finally {
    if (token === xfaLocateToken) locatingXfaPath.value = undefined;
  }
}

async function locateTemplateField(fieldItem: XfaTemplateField) {
  const snapshot = currentSnapshot.value;
  const targetKey = fieldItem.somPath || fieldItem.name;
  if (!snapshot || !targetKey || locatingXfaPath.value === targetKey) return;
  const token = ++xfaLocateToken;
  locatingXfaPath.value = targetKey;
  locatedXfa.value = undefined;
  const isCurrent = () =>
    token === xfaLocateToken &&
    currentSnapshot.value?.key === snapshot.key &&
    xfaActive.value &&
    !lifetime.signal.aborted;
  try {
    let field: XfaPageField | undefined;
    let highlight: StreamHighlight | undefined;
    if (dynamicXfa.value) {
      field = await pdfPreview.value?.locateXfaTemplateField(
        { somPath: fieldItem.somPath, name: fieldItem.name },
        snapshot.key,
        isCurrent,
      );
    } else {
      if (!currentStream.value) await loadStream(snapshot, streamLoading.value);
      if (!isCurrent()) return;
      if (!currentStream.value && streamError.value) {
        toast.error("读取页面数据流失败，请重试。");
        return;
      }
      highlight = findStaticXfaField(
        currentStream.value?.pages ?? [],
        {
          path: fieldItem.somPath || fieldItem.name,
          name: fieldItem.name,
          value: fieldItem.defaultValue ?? "",
        },
        currentXfa.value,
      );
    }
    if (!isCurrent()) return;
    const targetPage = field?.pageNumber ?? highlight?.pageNumber;
    if (!targetPage) {
      toast.info("页面中没有可定位的对应控件。");
      return;
    }
    locatedXfa.value = {
      path: targetKey,
      page: targetPage,
      highlight,
      field: field && { ...field, token },
    };
    page.value = targetPage;
    if (highlight) streamScrollToken.value++;
  } catch {
    if (isCurrent()) toast.error("读取页面位置失败，请重试。");
  } finally {
    if (token === xfaLocateToken) locatingXfaPath.value = undefined;
  }
}

function handleCanvasXfaSelect(payload: {
  pageNumber: number;
  elementId: string;
  name: string;
  somPath: string;
}) {
  const fields = currentXfa.value?.templateFields ?? [];
  if (fields.length === 0) return;

  const targetSom = payload.somPath.toLowerCase();
  const targetName = payload.name.toLowerCase();
  let matched: XfaTemplateField | undefined;

  if (targetSom) {
    matched =
      fields.find((f) => f.somPath.toLowerCase() === targetSom) ??
      fields.find((f) => {
        const s = f.somPath.toLowerCase();
        return s.endsWith(`.${targetSom}`) || targetSom.endsWith(`.${s}`);
      });
  }
  if (!matched && targetName) {
    matched = fields.find((f) => f.name.toLowerCase() === targetName);
  }
  if (!matched) {
    toast.info(
      `未在模板结构中匹配到字段 ${payload.name || payload.somPath || payload.elementId}。`,
    );
    return;
  }

  tab.value = "fields";
  selectedTemplateNodePath.value = matched.nodePath;
  locatedXfa.value = {
    path: matched.somPath || matched.name,
    page: payload.pageNumber,
    field: {
      pageNumber: payload.pageNumber,
      elementId: payload.elementId,
      token: ++xfaLocateToken,
    },
  };
}

function updateXfaBinding(nodePath: string, change: XfaBindingChange | undefined) {
  if (!change) xfaBindingDraft.value.delete(nodePath);
  else xfaBindingDraft.value.set(nodePath, change);
}

function resetXfaBindings() {
  xfaBindingDraft.value.clear();
}

function triggerPdfDownload(bytes: Uint8Array, filename: string) {
  const blob = new Blob([bytes as BlobPart], { type: "application/pdf" });
  const url = URL.createObjectURL(blob);
  const link = window.document.createElement("a");
  link.href = url;
  link.download = filename;
  window.document.body.appendChild(link);
  link.click();
  link.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function templateExportFilename(original: string) {
  const base = original.replace(/\.pdf$/i, "") || "document";
  return base.endsWith("-template") ? `${base}.pdf` : `${base}-template.pdf`;
}

async function applyXfaTemplateBindings(exportAfter: boolean) {
  const snapshot = currentSnapshot.value;
  if (!snapshot || busy.value || inspecting.value) return;

  if (xfaBindingDraft.value.size === 0) {
    if (exportAfter) {
      triggerPdfDownload(snapshot.bytes, templateExportFilename(snapshot.filename));
      toast.success("已导出当前 XFA PDF 模板。");
    }
    return;
  }

  if (!canEditXfaTemplate.value) return;
  const changes = [...xfaBindingDraft.value.values()];
  for (const item of changes) {
    if (item.bindMatch === "dataRef" && !item.bindRef?.trim()) {
      toast.error(`字段「${item.name || item.expectedName}」在数据引用模式下必须填写绑定路径。`);
      return;
    }
    if (item.name && /[.[\]\s]/.test(item.name)) {
      toast.error(`字段名称「${item.name}」不能包含句点、方括号或空白字符。`);
      return;
    }
  }

  busy.value = true;
  try {
    const edited = await editPdfXfaTemplate(
      snapshot.bytes,
      snapshot.filename,
      changes,
      lifetime.signal,
    );
    if (lifetime.signal.aborted) return;
    const reinspected = await inspectPdf(edited.bytes, edited.filename, lifetime.signal);
    if (lifetime.signal.aborted) return;

    const nextSnapshot: PdfSnapshot = {
      key: nextSnapshotKey(reinspected.sha256),
      filename: edited.filename,
      bytes: edited.bytes,
      pageCount: reinspected.pageCount,
      inspected: reinspected,
      kind: "EDITED",
    };
    currentSnapshot.value = nextSnapshot;
    resetEditingState();
    void loadXfa(nextSnapshot, true);
    if (exportAfter) {
      triggerPdfDownload(edited.bytes, edited.filename);
      toast.success("模板绑定已更新并导出新 PDF 模板。");
    } else {
      toast.success("XFA 模板绑定已更新，可在右侧继续查看或导出。");
    }
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      toast.error(errorText(failure));
    }
  } finally {
    busy.value = false;
  }
}

async function loadStream(snapshot: PdfSnapshot, force = false) {
  if (!snapshot.inspected) return;
  if (!force && streamCache.value?.snapshotKey === snapshot.key) return;
  if (!force && streamLoading.value && streamRequestKey === snapshot.key) return;

  cancelStreamRequest();
  const request = new AbortController();
  streamRequest = request;
  streamRequestKey = snapshot.key;
  streamLoading.value = true;
  streamError.value = "";

  try {
    const data = await inspectPdfStream(snapshot.bytes, snapshot.filename, request.signal);
    if (request.signal.aborted || currentSnapshot.value?.key !== snapshot.key) return;
    streamCache.value = { snapshotKey: snapshot.key, data };
  } catch (failure) {
    if (request.signal.aborted || currentSnapshot.value?.key !== snapshot.key) return;
    streamError.value = errorText(failure);
  } finally {
    if (streamRequest === request) {
      streamRequest = undefined;
      streamRequestKey = undefined;
      streamLoading.value = false;
    }
  }
}

function handleSelectStreamEvent(payload: StreamHighlight & { eventIndex: number }) {
  activeStreamItem.value = {
    key: streamEventKey(payload.pageNumber, payload.eventIndex),
    pageNumber: payload.pageNumber,
    rect: payload.rect,
    kind: payload.kind,
  };
  page.value = payload.pageNumber;
  streamScrollToken.value += 1;
  streamFlashToken.value += 1;
}

function handlePreviewSelectStreamEvent(payload: StreamHighlight & { eventIndex: number }) {
  activeStreamItem.value = {
    key: streamEventKey(payload.pageNumber, payload.eventIndex),
    pageNumber: payload.pageNumber,
    rect: payload.rect,
    kind: payload.kind,
  };
  page.value = payload.pageNumber;
  streamRevealToken.value += 1;
}

function handleHoverStreamEvent(payload: (StreamHighlight & { eventIndex: number }) | undefined) {
  hoveredStreamItem.value = payload
    ? {
        key: streamEventKey(payload.pageNumber, payload.eventIndex),
        pageNumber: payload.pageNumber,
        rect: payload.rect,
        kind: payload.kind,
      }
    : undefined;
}

function retryStream() {
  const snapshot = currentSnapshot.value;
  if (snapshot?.inspected) {
    void loadStream(snapshot, true);
  }
}

async function initialize() {
  try {
    health.value = await api<Health>("/system/health", { signal: lifetime.signal });
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      toast.error(errorText(failure));
    }
  }
}

function triggerFilePick() {
  if (busy.value || inspecting.value) return;
  fileInput.value?.click();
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
  if (!file) return;
  requestOpenFile(file);
}

function handleDroppedFile(file: File) {
  if (base64Open.value) {
    base64Drawer.value?.loadLocalFileForEncode(file);
    return;
  }
  requestOpenFile(file);
}

const { dragging, handlers: dropHandlers } = useFileDrop({
  disabled: () => busy.value || inspecting.value || Boolean(confirmation.value),
  onFile: handleDroppedFile,
  onError: (message) => {
    toast.error(message);
  },
});

async function openLocalFile(file: File) {
  if (busy.value || inspecting.value) return;
  if (file.size === 0) {
    toast.error("请选择有效的 PDF 文件。");
    return;
  }
  if (file.size > MAX_BYTES) {
    toast.error("文件超过 25 MiB 上限。");
    return;
  }

  inspectRequest?.abort();
  const request = new AbortController();
  inspectRequest = request;
  inspecting.value = true;

  try {
    const bytes = new Uint8Array(await file.arrayBuffer());
    if (request.signal.aborted) return;
    const result = await inspectPdf(bytes, file.name, request.signal);
    if (request.signal.aborted) return;
    const snapshot: PdfSnapshot = {
      key: nextSnapshotKey(result.sha256),
      filename: result.name || file.name,
      bytes,
      pageCount: result.pageCount,
      inspected: result,
      kind: "ORIGINAL",
    };
    originalSnapshot.value = snapshot;
    currentSnapshot.value = snapshot;
    resetEditingState();
    page.value = 1;
    tab.value = "fields";
    toast.success("PDF 已在本地载入并完成解析（服务端不保存文件）。");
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

function handleLocalPreviewLoaded(payload: { bytes: Uint8Array; filename: string }) {
  inspectRequest?.abort();
  inspecting.value = false;
  originalSnapshot.value = undefined;
  currentSnapshot.value = {
    key: nextSnapshotKey("local"),
    filename: payload.filename,
    bytes: payload.bytes,
    kind: "LOCAL_PREVIEW",
  };
  resetEditingState();
  page.value = 1;
  tab.value = "fields";
}

function handlePreviewLoaded(snapshotKey: string, pageCount: number, dynamic: boolean) {
  const current = currentSnapshot.value;
  if (!current || current.key !== snapshotKey) return;
  currentSnapshot.value = { ...current, pageCount, dynamicXfa: dynamic };
  page.value = Math.min(page.value, Math.max(1, pageCount));
}

async function inspectCurrentSnapshot() {
  const snapshot = currentSnapshot.value;
  if (!snapshot || snapshot.inspected || busy.value || inspecting.value) return;
  if (snapshot.bytes.byteLength > MAX_BYTES) {
    toast.error("文件超过 25 MiB 上限。");
    return;
  }

  inspectRequest?.abort();
  const request = new AbortController();
  inspectRequest = request;
  inspecting.value = true;
  const targetKey = snapshot.key;

  try {
    const result = await inspectPdf(snapshot.bytes, snapshot.filename, request.signal);
    if (request.signal.aborted || currentSnapshot.value?.key !== targetKey) return;
    const upgraded: PdfSnapshot = {
      ...currentSnapshot.value,
      key: nextSnapshotKey(result.sha256),
      filename: result.name || snapshot.filename,
      pageCount: currentSnapshot.value.pageCount ?? result.pageCount,
      inspected: result,
      kind: "ORIGINAL",
    };
    originalSnapshot.value = upgraded;
    currentSnapshot.value = upgraded;
    resetEditingState();
    page.value = Math.min(page.value, Math.max(1, upgraded.pageCount ?? 0));
    tab.value = "fields";
    setBase64Open(false);
    toast.success("已完成字段与签章能力解析。");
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

function restoreOriginal() {
  const original = originalSnapshot.value;
  if (!original || busy.value || inspecting.value) return;
  askDiscard("恢复到最初打开的原件？", "当前编辑或签章结果将被替换为本次打开的原件。", () => {
    currentSnapshot.value = original;
    resetEditingState();
    page.value = 1;
    toast.info("已恢复至最初打开的本地原件。");
  });
}

function downloadCurrent() {
  const snapshot = currentSnapshot.value;
  if (!snapshot) return;
  const blob = new Blob([snapshot.bytes as BlobPart], { type: "application/pdf" });
  const url = URL.createObjectURL(blob);
  const link = window.document.createElement("a");
  link.href = url;
  link.download = snapshot.filename;
  window.document.body.appendChild(link);
  link.click();
  link.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function recordChange(name: string, value: FieldValue) {
  const field = inspected.value?.fields.find((current) => current.fullName === name);
  if (!field || field.readOnly) return;
  fieldErrors.value.delete(name);
  if (field.value === value) draft.value.delete(name);
  else draft.value.set(name, value);
}

async function selectField(name: string) {
  if (!inspected.value) return;
  active.value = name;
  setBase64Open(false);
  tab.value = "fields";
  const index = inspected.value.fields.findIndex((field) => field.fullName === name);
  await nextTick();
  if (active.value !== name || index < 0) return;
  const element = document.getElementById(`pdf-field-${index}`);
  element?.scrollIntoView({ block: "nearest", inline: "nearest" });
  element?.focus({ preventScroll: true });
}

function locate(name: string, targetPage: number) {
  active.value = name;
  page.value = targetPage;
}

async function applyEdits() {
  const snapshot = currentSnapshot.value;
  if (!snapshot?.inspected?.editable || !dirty.value || busy.value || inspecting.value) {
    return;
  }
  if (draft.value.size > 100) {
    toast.error("单次应用最多可修改 100 个字段。");
    return;
  }

  busy.value = true;
  fieldErrors.value.clear();
  try {
    const edited = await editPdf(
      snapshot.bytes,
      snapshot.filename,
      [...draft.value].map(([fullName, value]) => ({ fullName, value })),
      lifetime.signal,
    );
    if (lifetime.signal.aborted) return;
    const reinspected = await inspectPdf(edited.bytes, edited.filename, lifetime.signal);
    if (lifetime.signal.aborted) return;
    currentSnapshot.value = {
      key: nextSnapshotKey(reinspected.sha256),
      filename: edited.filename,
      bytes: edited.bytes,
      pageCount: reinspected.pageCount,
      inspected: reinspected,
      kind: "EDITED",
    };
    resetEditingState();
    toast.success("字段修改已回写并重新校验，可直接预览或下载。");
  } catch (failure) {
    if (lifetime.signal.aborted) return;
    toast.error(errorText(failure));
    if (failure instanceof RequestError) {
      for (const item of failure.problem.errors ?? []) {
        fieldErrors.value.set(item.fullName, item.code);
      }
    }
  } finally {
    busy.value = false;
  }
}

async function handleSigned(result: BinaryPdfResult) {
  busy.value = true;
  try {
    const reinspected = await inspectPdf(result.bytes, result.filename, lifetime.signal);
    if (lifetime.signal.aborted) return;
    currentSnapshot.value = {
      key: nextSnapshotKey(reinspected.sha256),
      filename: result.filename,
      bytes: result.bytes,
      pageCount: reinspected.pageCount,
      inspected: reinspected,
      kind: "SIGNED",
    };
    resetEditingState();
    toast.success("签章与验签已通过，已加载已签 PDF，可直接下载保存。");
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      toast.error(errorText(failure));
    }
  } finally {
    busy.value = false;
  }
}

const stampModeLabel: Record<string, string> = {
  UNSIGNED_FIELD: "已有未签名域",
  KEYWORD: "关键字定位",
  PLACEMENT: "指定坐标",
  DEFAULT_FALLBACK: "未命中关键字，已回退末页默认位置",
  DEFAULT_LAST_PAGE: "末页默认位置",
};

async function handleMockStamped(result: MockStampResult) {
  busy.value = true;
  try {
    const reinspected = await inspectPdf(result.bytes, result.filename, lifetime.signal);
    if (lifetime.signal.aborted) return;
    currentSnapshot.value = {
      key: nextSnapshotKey(reinspected.sha256),
      filename: result.filename,
      bytes: result.bytes,
      pageCount: reinspected.pageCount,
      inspected: reinspected,
      kind: "MOCK_STAMPED",
    };
    resetEditingState();
    if (result.stampPage && result.stampPage <= reinspected.pageCount) {
      page.value = result.stampPage;
    }
    const modeDesc = (result.stampMode && stampModeLabel[result.stampMode]) || "默认定位";
    const scopeDesc = result.allPages
      ? `全 ${reinspected.pageCount} 页`
      : result.stampPage
        ? `第 ${result.stampPage} 页`
        : "目标页";
    const sigDesc = result.signatureState ? "已写入模拟数字签名" : "纯可视化印章";
    toast.success(`模拟盖章完成（${modeDesc} · ${scopeDesc} · ${sigDesc}），可检查签名或下载。`);
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      toast.error(errorText(failure));
    }
  } finally {
    busy.value = false;
  }
}

function beforeUnload(event: BeforeUnloadEvent) {
  event.preventDefault();
  event.returnValue = "";
}

function startSidebarResize(event: PointerEvent) {
  if (event.button !== 0) return;
  const handle = event.currentTarget as HTMLElement | null;
  if (!handle) return;
  event.preventDefault();
  sidebarDrag = {
    pointerId: event.pointerId,
    startX: event.clientX,
    startWidth: sidebarWidth.value,
  };
  resizingSidebar.value = true;
  handle.setPointerCapture(event.pointerId);
}

function moveSidebarResize(event: PointerEvent) {
  if (!sidebarDrag || event.pointerId !== sidebarDrag.pointerId) return;
  sidebarWidth.value = clampSidebarWidth(
    sidebarDrag.startWidth + (sidebarDrag.startX - event.clientX),
  );
}

function endSidebarResize(event: PointerEvent) {
  if (!sidebarDrag || event.pointerId !== sidebarDrag.pointerId) return;
  const handle = event.currentTarget as HTMLElement | null;
  if (handle?.hasPointerCapture(event.pointerId)) {
    handle.releasePointerCapture(event.pointerId);
  }
  sidebarDrag = null;
  resizingSidebar.value = false;
  persistSidebarWidth(sidebarWidth.value);
}

function resetSidebarWidth() {
  sidebarWidth.value = clampSidebarWidth(DEFAULT_SIDEBAR_WIDTH);
  persistSidebarWidth(sidebarWidth.value);
}

function handleSidebarResizeKeydown(event: KeyboardEvent) {
  const step = event.shiftKey ? 48 : 16;
  if (event.key === "ArrowLeft") {
    event.preventDefault();
    sidebarWidth.value = clampSidebarWidth(sidebarWidth.value + step);
    persistSidebarWidth(sidebarWidth.value);
  } else if (event.key === "ArrowRight") {
    event.preventDefault();
    sidebarWidth.value = clampSidebarWidth(sidebarWidth.value - step);
    persistSidebarWidth(sidebarWidth.value);
  } else if (event.key === "Home" || event.key === "Enter") {
    event.preventDefault();
    resetSidebarWidth();
  }
}

watch(
  () => route.query.tool,
  (tool) => {
    if (tool === "base64") {
      base64Open.value = true;
    }
  },
  { immediate: true },
);

watch([tab, base64Open], () => {
  hoveredStreamItem.value = undefined;
});

watch([streamSyncEnabled, () => currentSnapshot.value?.key], ([enabled]) => {
  if (!enabled) {
    if (dynamicXfa.value) cancelStreamRequest();
    return;
  }
  const snapshot = currentSnapshot.value;
  if (snapshot?.inspected) {
    void loadStream(snapshot);
  }
});

watch([xfaActive, () => currentSnapshot.value?.key], ([enabled]) => {
  if (!enabled) return;
  const snapshot = currentSnapshot.value;
  if (snapshot?.inspected) {
    void loadXfa(snapshot);
  }
});

watch(dirty, (value) => {
  if (value) window.addEventListener("beforeunload", beforeUnload);
  else window.removeEventListener("beforeunload", beforeUnload);
});

onMounted(() => {
  void initialize();
});
onBeforeRouteLeave(() => {
  if (busy.value || inspecting.value) return false;
  if (!dirty.value) return true;
  return new Promise<boolean>((resolve) => {
    askDiscard(
      "放弃未应用的修改？",
      "离开当前页面后，浏览器内存中的 PDF 与字段草稿将被清空。",
      () => resolve(true),
      () => resolve(false),
    );
  });
});
onBeforeUnmount(() => {
  lifetime.abort();
  inspectRequest?.abort();
  cancelStreamRequest();
  cancelXfaRequest();
  window.removeEventListener("beforeunload", beforeUnload);
});
</script>

<template>
  <div
    class="workbench-shell relative flex h-full w-full flex-col bg-background text-foreground"
    :class="{ 'select-none': resizingSidebar }"
    v-on="dropHandlers"
  >
    <div
      v-if="dragging"
      class="apple-frosted pointer-events-none absolute inset-0 z-30 flex flex-col items-center justify-center p-6"
      aria-hidden="true"
    >
      <div
        class="flex flex-col items-center gap-3 rounded-lg border-2 border-dashed border-primary bg-card/95 px-10 py-8 text-center"
      >
        <div class="flex size-12 items-center justify-center rounded-full bg-primary/10">
          <Upload class="size-6 text-primary" />
        </div>
        <p class="text-[17px] font-semibold tracking-[-0.018em] text-foreground">
          {{
            base64Open
              ? "松开鼠标以本地预览并编码为 Base64"
              : currentSnapshot
                ? "松开鼠标以打开新的 PDF 文件"
                : "松开鼠标以载入本地 PDF 文件"
          }}
        </p>
        <p class="text-[13px] text-muted-foreground">
          {{
            base64Open
              ? "仅在浏览器本地处理（不上传服务端），单个 PDF 上限 8 MiB"
              : "单个 PDF 文件，上限 25 MiB"
          }}
        </p>
      </div>
    </div>

    <input
      ref="fileInput"
      type="file"
      accept="application/pdf,.pdf"
      class="sr-only"
      @change="onFileSelected"
    />

    <div
      v-if="currentSnapshot"
      class="apple-frosted relative flex shrink-0 flex-wrap items-center justify-between gap-3 border-b border-foreground/[0.08] py-2.5 pr-14 pl-4 sm:pr-16 sm:pl-5"
    >
      <div class="flex min-w-0 flex-wrap items-center gap-2.5">
        <h2 class="text-[16px] font-semibold tracking-[-0.018em] text-foreground break-words">
          {{ currentSnapshot.filename }}
        </h2>
        <StatusBadge v-if="currentSnapshot.kind === 'SIGNED'" tone="ok">已验签</StatusBadge>
        <StatusBadge v-else-if="currentSnapshot.kind === 'MOCK_STAMPED'" tone="ok">
          已模拟盖章
        </StatusBadge>
        <StatusBadge v-else-if="inspected?.hasSignature" tone="warn">检测到签名</StatusBadge>
        <StatusBadge v-else-if="currentSnapshot.kind === 'EDITED'" tone="ok">已编辑</StatusBadge>
        <StatusBadge v-else-if="currentSnapshot.kind === 'LOCAL_PREVIEW'" tone="ok">
          仅本地预览
        </StatusBadge>
        <StatusBadge v-else>本地原件</StatusBadge>
        <small class="text-[12px] tabular-nums text-muted-foreground">
          {{ inspected ? `${inspected.format} · ` : "" }}
          {{ currentSnapshot.pageCount ? `${currentSnapshot.pageCount} 页 · ` : "" }}
          {{ formatBytes(currentSnapshot.bytes.byteLength) }}
        </small>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <StatusBadge v-if="health && !health.features.writeEnabled" tone="warn">
          只读模式
        </StatusBadge>
        <Button as-child variant="outline" size="sm">
          <RouterLink :to="{ name: 'composer' }">
            <LayoutGrid class="size-3.5" />
            表单拼装器
          </RouterLink>
        </Button>
        <Button
          type="button"
          variant="outline"
          size="sm"
          :class="base64Open ? 'border-primary text-primary' : ''"
          :aria-expanded="base64Open"
          aria-controls="base64-drawer"
          @click="setBase64Open(!base64Open)"
        >
          <ArrowLeftRight class="size-3.5" />
          PDF ⇄ Base64
        </Button>
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="busy || inspecting"
          @click="triggerFilePick"
        >
          <Upload class="size-3.5" />
          打开其他 PDF
        </Button>
        <Button
          v-if="!inspected"
          type="button"
          variant="secondary"
          size="sm"
          :disabled="busy || inspecting"
          @click="inspectCurrentSnapshot"
        >
          <FileSearch class="size-3.5" />
          {{ inspecting ? "正在解析…" : "解析字段与签章" }}
        </Button>
        <Button
          v-if="canRestoreOriginal"
          type="button"
          variant="outline"
          size="sm"
          :disabled="busy || inspecting"
          @click="restoreOriginal"
        >
          <RotateCcw class="size-3.5" />
          恢复原件
        </Button>
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="busy || inspecting"
          @click="downloadCurrent"
        >
          <Download class="size-3.5" />
          下载当前 PDF
        </Button>
      </div>

      <div class="absolute top-2.5 right-4 sm:right-5">
        <ThemeToggle />
      </div>
    </div>

    <div
      v-else
      class="apple-frosted flex shrink-0 items-center justify-between border-b border-foreground/[0.08] px-4 py-2.5 sm:px-5"
    >
      <span class="text-[13px] font-semibold tracking-[-0.01em] text-foreground">ZPDF 工作台</span>
      <ThemeToggle />
    </div>

    <main class="workbench-main min-h-0 flex-1">
      <div
        v-if="currentSnapshot"
        class="reading-layout"
        :style="{ '--sidebar-width': `${sidebarWidth}px` }"
      >
        <PdfPreview
          ref="pdfPreview"
          :key="currentSnapshot.key"
          :snapshot-key="currentSnapshot.key"
          :bytes="currentSnapshot.bytes"
          :page-number="page"
          :page-count="currentSnapshot.pageCount"
          :pdf-format="inspected?.format"
          :inspected="Boolean(inspected)"
          :has-signature="inspected?.hasSignature === true"
          :editable="inspected?.editable === true"
          :markers="displayedMarkers"
          :active-field="active"
          :placement="displayedPlacement"
          :placement-enabled="
            !base64Open && tab === 'signing' && canPickPlacement && !busy && !inspecting && !dirty
          "
          :stream-highlight="displayedStreamHighlight"
          :stream-hover="displayedStreamHover"
          :stream-pages="streamSyncEnabled ? currentStream?.pages : undefined"
          :stream-sync-enabled="streamSyncEnabled"
          :stream-scroll-token="streamScrollToken"
          :stream-flash-token="streamFlashToken"
          :xfa-target="xfaActive ? locatedXfa?.field : undefined"
          @loaded="handlePreviewLoaded"
          @placement="signaturePlacement = $event"
          @page="page = $event"
          @field="selectField"
          @stream-hover="handleHoverStreamEvent"
          @stream-select="handlePreviewSelectStreamEvent"
          @xfa-select="handleCanvasXfaSelect"
        />

        <div class="details relative flex min-h-0 min-w-0 flex-col border-l border-border bg-card">
          <div
            role="separator"
            aria-orientation="vertical"
            aria-label="调整右侧栏宽度"
            :aria-valuenow="sidebarWidth"
            :aria-valuemin="MIN_SIDEBAR_WIDTH"
            :aria-valuemax="MAX_SIDEBAR_WIDTH"
            tabindex="0"
            class="group/sidebar-resize absolute inset-y-0 -left-1 z-20 w-2 cursor-col-resize touch-none bg-transparent outline-none max-[960px]:hidden"
            @pointerdown="startSidebarResize"
            @pointermove="moveSidebarResize"
            @pointerup="endSidebarResize"
            @pointercancel="endSidebarResize"
            @dblclick="resetSidebarWidth"
            @keydown="handleSidebarResizeKeydown"
          >
            <span
              aria-hidden="true"
              class="pointer-events-none absolute inset-y-0 left-1/2 w-px -translate-x-1/2 transition-colors duration-150 group-hover/sidebar-resize:bg-foreground/25 group-focus-visible/sidebar-resize:bg-foreground/35"
              :class="resizingSidebar ? 'bg-foreground/40' : 'bg-transparent'"
            />
          </div>

          <Tabs
            v-if="inspected"
            :model-value="tab"
            activation-mode="manual"
            :unmount-on-hide="false"
            class="flex min-h-0 min-w-0 flex-1 flex-col"
            @update:model-value="
              (value) => {
                tab = String(value);
              }
            "
          >
            <div class="shrink-0 border-b border-foreground/[0.06] bg-card px-3.5 py-2.5">
              <TabsList aria-label="文档详情">
                <TabsTrigger value="fields" class="gap-1 px-2 text-[12px]">
                  <SlidersHorizontal class="size-3.5" />
                  字段
                </TabsTrigger>
                <TabsTrigger value="signing" class="gap-1 px-2 text-[12px]">
                  <Stamp class="size-3.5" />
                  签章与验签
                </TabsTrigger>
                <TabsTrigger value="stream" class="gap-1 px-2 text-[12px]">
                  <Code2 class="size-3.5" />
                  数据流
                </TabsTrigger>
              </TabsList>
            </div>
            <TabsContent value="fields" class="detail-panel p-4">
              <XfaInspector
                v-if="isXfaDocument"
                :xfa="currentXfa"
                :loading="xfaLoading"
                :error="xfaError"
                :filename="currentSnapshot.filename"
                :active="tab === 'fields'"
                :dynamic-xfa="dynamicXfa"
                :can-edit-template="canEditXfaTemplate"
                :edit-disabled-reason="xfaEditDisabledReason"
                :busy="busy || inspecting"
                :binding-draft="xfaBindingDraft"
                :selected-template-node-path="selectedTemplateNodePath"
                :locating-path="locatingXfaPath"
                :located-field="locatedXfa"
                @retry="retryXfa"
                @locate="locateXfa"
                @locate-template="locateTemplateField"
                @select-template="selectedTemplateNodePath = $event"
                @update-binding="updateXfaBinding"
                @reset-bindings="resetXfaBindings"
                @apply-bindings="applyXfaTemplateBindings"
              />
              <FieldEditor
                v-else
                :view="inspected"
                :draft="draft"
                :active="active"
                :errors="fieldErrors"
                :busy="busy || inspecting"
                @change="recordChange"
                @locate="locate"
                @save="applyEdits"
              />
            </TabsContent>
            <TabsContent value="signing" class="detail-panel p-4">
              <SigningPanel
                :snapshot-key="currentSnapshot.key"
                :bytes="currentSnapshot.bytes"
                :filename="currentSnapshot.filename"
                :inspected="inspected"
                :signed-by-workbench="currentSnapshot.kind === 'SIGNED'"
                :mock-stamped-by-workbench="currentSnapshot.kind === 'MOCK_STAMPED'"
                :enabled="health?.features.signingEnabled === true"
                :write-enabled="health?.features.writeEnabled === true"
                :can-mock-stamp="canMockStamp"
                :blocked="busy || inspecting"
                :unsaved="dirty"
                :placement="canPickPlacement ? signaturePlacement : undefined"
                @submitting="busy = $event"
                @signed="handleSigned"
                @mock-stamped="handleMockStamped"
              />
            </TabsContent>
            <TabsContent
              value="stream"
              class="min-h-0 flex-1 flex-col p-4 data-[state=active]:flex max-[960px]:h-[max(26rem,70dvh)] max-[960px]:flex-none"
            >
              <InfoNotice
                v-if="dynamicXfa"
                tone="info"
                title="动态 XFA 页面"
                description="页面由表单模板和数据生成，此视图仅适用于标准 PDF 页面内容流。"
              />
              <StreamInspector
                v-else
                :stream="currentStream"
                :loading="streamLoading"
                :error="streamError"
                :page-number="page"
                :selected-key="activeStreamItem?.key ?? null"
                :hovered-key="hoveredStreamItem?.key ?? null"
                :reveal-token="streamRevealToken"
                :keyword="streamKeyword"
                :active="tab === 'stream'"
                @update:keyword="streamKeyword = $event"
                @retry="retryStream"
                @select="handleSelectStreamEvent"
                @hover="handleHoverStreamEvent"
                @jump-page="page = $event"
              />
            </TabsContent>
          </Tabs>
          <div
            v-else
            class="flex min-h-0 min-w-0 flex-1 flex-col items-start justify-center gap-3.5 p-7"
          >
            <StatusBadge tone="ok">仅本地预览</StatusBadge>
            <h3 class="text-[17px] font-semibold tracking-[-0.018em] text-foreground">
              尚未上传服务端解析
            </h3>
            <p class="text-[14px] leading-relaxed tracking-[-0.012em] text-muted-foreground">
              当前 PDF 仅在浏览器内存中离线渲染。如需识别 AcroForm
              字段、修改表单值或执行签章与验签，请按需触发解析。
            </p>
            <div class="flex flex-wrap items-center gap-2.5 pt-1">
              <Button
                type="button"
                variant="default"
                size="sm"
                :disabled="busy || inspecting"
                @click="inspectCurrentSnapshot"
              >
                <FileSearch class="size-3.5" />
                {{ inspecting ? "正在解析…" : "解析字段与签章" }}
              </Button>
              <Button type="button" variant="outline" size="sm" @click="setBase64Open(true)">
                <ArrowLeftRight class="size-3.5" />
                打开 PDF ⇄ Base64
              </Button>
            </div>
          </div>
        </div>
      </div>

      <div
        v-else-if="inspecting"
        class="flex h-full min-h-[24rem] flex-col items-center justify-center gap-4 bg-background px-6 py-10 text-center"
        role="status"
        aria-label="正在解析本地 PDF"
      >
        <div
          class="apple-product-shadow flex aspect-[1/1.414] w-full max-w-[320px] flex-col justify-between rounded-[2px] bg-card p-6 ring-1 ring-foreground/[0.06]"
          aria-hidden="true"
        >
          <div class="space-y-4">
            <div class="space-y-2">
              <div class="h-4 w-2/5 rounded bg-foreground/[0.08] motion-safe:animate-pulse" />
              <div class="h-2.5 w-1/4 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
            </div>
            <div class="h-px w-full bg-foreground/[0.06]" />
            <div class="space-y-2">
              <div class="h-2.5 w-full rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
              <div class="h-2.5 w-[90%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
              <div class="h-2.5 w-[76%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
            </div>
            <div class="h-14 rounded bg-foreground/[0.04] motion-safe:animate-pulse" />
          </div>
          <div class="h-2 w-16 self-end rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
        </div>
        <p class="text-[14px] font-normal tracking-[-0.012em] text-muted-foreground">
          正在解析本地 PDF…
        </p>
      </div>

      <div
        v-else
        class="flex h-full min-h-[26rem] flex-col items-center justify-center bg-background px-6 py-16 text-center"
      >
        <div class="flex max-w-xl flex-col items-center gap-5">
          <div
            class="flex size-14 items-center justify-center rounded-lg border border-foreground/[0.06] bg-card"
            aria-hidden="true"
          >
            <FileText class="size-7 stroke-[1.5] text-foreground/80" />
          </div>
          <div class="space-y-3">
            <h2
              class="text-[32px] font-semibold leading-[1.12] tracking-[-0.025em] text-foreground text-balance sm:text-[40px]"
            >
              PDF 无状态处理工作台
            </h2>
            <p
              class="mx-auto max-w-lg text-[15px] leading-[1.5] tracking-[-0.014em] text-muted-foreground text-pretty sm:text-[17px]"
            >
              选择或拖入本地 PDF（≤ 25 MiB），即可离线预览、编辑 AcroForm
              字段、执行签章验签，或使用纯本地 PDF ⇄ Base64 互转工具。
            </p>
          </div>
          <div class="flex flex-wrap items-center justify-center gap-3 pt-1">
            <Button
              type="button"
              variant="default"
              size="lg"
              :disabled="busy || inspecting"
              @click="triggerFilePick"
            >
              <Upload class="size-4" />
              选择本地 PDF
            </Button>
            <Button type="button" variant="secondary-pill" size="lg" @click="setBase64Open(true)">
              <ArrowLeftRight class="size-4" />
              打开 PDF ⇄ Base64
            </Button>
            <Button as-child variant="outline" size="lg" class="rounded-full">
              <RouterLink :to="{ name: 'composer' }">
                <LayoutGrid class="size-4" />
                表单控件拼装器
              </RouterLink>
            </Button>
          </div>
          <StatusBadge v-if="health && !health.features.writeEnabled" tone="warn">
            只读模式
          </StatusBadge>
          <p class="pt-1 text-[12px] tracking-[-0.01em] text-apple-ink-48">
            所有文档仅驻留于当前浏览器内存，服务端不落盘保存
          </p>
        </div>
      </div>
    </main>

    <Base64Drawer
      ref="base64Drawer"
      :open="base64Open"
      :filename="currentSnapshot?.filename"
      :bytes="currentSnapshot?.bytes"
      :inspected="Boolean(inspected)"
      :busy="busy || inspecting"
      :confirm-replace="askDiscard"
      @close="setBase64Open(false)"
      @loaded-local="handleLocalPreviewLoaded"
      @inspect="inspectCurrentSnapshot"
      @download="downloadCurrent"
    />

    <AlertDialog
      :open="Boolean(confirmation)"
      @update:open="
        (open) => {
          if (!open) closeDialog(false);
        }
      "
    >
      <AlertDialogContent
        @close-auto-focus="
          (event) => {
            event.preventDefault();
            returnFocus?.focus();
            returnFocus = null;
          }
        "
      >
        <div class="space-y-2">
          <AlertDialogTitle class="text-[17px] font-semibold tracking-[-0.018em] text-foreground">
            {{ confirmation?.title }}
          </AlertDialogTitle>
          <AlertDialogDescription
            class="text-[14px] leading-relaxed tracking-[-0.01em] text-muted-foreground"
          >
            {{ confirmation?.description }}
          </AlertDialogDescription>
        </div>
        <div class="flex justify-end gap-2.5">
          <AlertDialogCancel as-child>
            <Button type="button" variant="outline" size="sm">继续编辑</Button>
          </AlertDialogCancel>
          <Button type="button" variant="default" size="sm" @click="closeDialog(true)">
            确认放弃
          </Button>
        </div>
      </AlertDialogContent>
    </AlertDialog>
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

.detail-panel {
  flex: 1 1 0%;
  min-height: 0;
  overflow: auto;
  overscroll-behavior: contain;
  scrollbar-gutter: stable;
}

@media (max-width: 960px) {
  .workbench-shell {
    height: auto;
    min-height: 100dvh;
  }
  .reading-layout {
    grid-template-columns: minmax(0, 1fr);
    height: auto;
  }
  .details {
    border-left: 0;
    border-top: 1px solid var(--border);
  }
  .detail-panel {
    max-height: 70dvh;
  }
}
</style>
