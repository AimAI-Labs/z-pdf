<script setup lang="ts">
import {
  ArrowLeftRight,
  Code2,
  Download,
  FileSearch,
  FileText,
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
import { onBeforeRouteLeave, useRoute, useRouter } from "vue-router";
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
import {
  api,
  editPdf,
  errorText,
  inspectPdf,
  inspectPdfStream,
  RequestError,
  type BinaryPdfResult,
  type FieldValue,
  type Health,
  type InspectResult,
  type PdfStreamResult,
  type SignaturePlacement,
  type StreamHighlight,
} from "./api";
import { streamEventKey } from "./streamSearch";

type SnapshotKind = "LOCAL_PREVIEW" | "ORIGINAL" | "EDITED" | "SIGNED";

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
const route = useRoute();
const router = useRouter();
const fileInput = useTemplateRef<HTMLInputElement>("fileInput");
const base64Drawer = useTemplateRef<InstanceType<typeof Base64Drawer>>("base64Drawer");

const health = shallowRef<Health>();
const originalSnapshot = shallowRef<PdfSnapshot>();
const currentSnapshot = shallowRef<PdfSnapshot>();
const draft = ref(new Map<string, FieldValue>());
const fieldErrors = ref(new Map<string, string>());
const active = ref<string | null>(null);
const page = ref(1);
const tab = ref("fields");
const base64Open = ref(false);
const busy = ref(false);
const inspecting = ref(false);
const signaturePlacement = shallowRef<SignaturePlacement>();
const streamCache = shallowRef<{ snapshotKey: string; data: PdfStreamResult }>();
const streamLoading = ref(false);
const streamError = ref("");
const streamKeyword = ref("");
const activeStreamItem = shallowRef<StreamHighlight & { key: string }>();
const hoveredStreamItem = shallowRef<StreamHighlight & { key: string }>();
const streamRevealToken = ref(0);
const streamScrollToken = ref(0);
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
let snapshotSeq = 0;
const lifetime = new AbortController();

const inspected = computed(() => currentSnapshot.value?.inspected);
const dynamicXfa = computed(() => currentSnapshot.value?.dynamicXfa === true);
const markers = computed(
  () =>
    inspected.value?.fields.flatMap((field) =>
      field.widgets
        .filter((widget) => widget.pageIndex + 1 === page.value)
        .map((widget) => ({ name: field.fullName, rect: widget.rect })),
    ) ?? [],
);
const dirty = computed(() => draft.value.size > 0);
const canRestoreOriginal = computed(
  () =>
    Boolean(originalSnapshot.value) &&
    Boolean(currentSnapshot.value) &&
    currentSnapshot.value?.key !== originalSnapshot.value?.key,
);
const supportsPlacement = computed(() => inspected.value?.capabilities.canPlaceSignature === true);
const displayedPlacement = computed(() => {
  if (base64Open.value || tab.value !== "signing") return undefined;
  return supportsPlacement.value ? signaturePlacement.value : undefined;
});
const currentStream = computed(() => {
  const key = currentSnapshot.value?.key;
  const cached = streamCache.value;
  return key && cached?.snapshotKey === key ? cached.data : undefined;
});
const streamSyncEnabled = computed(
  () => !base64Open.value && tab.value === "stream" && !dynamicXfa.value,
);
const displayedMarkers = computed(() => (streamSyncEnabled.value ? [] : markers.value));
const currentPageStreamEvents = computed(
  () => currentStream.value?.pages.find((item) => item.pageNumber === page.value)?.events ?? [],
);
const displayedStreamHighlight = computed(() => {
  if (!streamSyncEnabled.value) return undefined;
  return activeStreamItem.value;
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

function resetEditingState() {
  draft.value.clear();
  fieldErrors.value.clear();
  signaturePlacement.value = undefined;
  active.value = null;
  activeStreamItem.value = undefined;
  hoveredStreamItem.value = undefined;
  streamError.value = "";
  cancelStreamRequest();
  if (streamCache.value?.snapshotKey !== currentSnapshot.value?.key) {
    streamCache.value = undefined;
    streamKeyword.value = "";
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

function beforeUnload(event: BeforeUnloadEvent) {
  event.preventDefault();
  event.returnValue = "";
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

watch([tab, base64Open, page], () => {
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
  window.removeEventListener("beforeunload", beforeUnload);
});
</script>

<template>
  <section class="space-y-4 text-foreground">
    <header class="flex flex-wrap items-center justify-between gap-3">
      <div class="space-y-0.5">
        <h1 class="text-xl font-semibold tracking-tight text-foreground">PDF 无状态处理工作台</h1>
        <p class="text-xs text-muted-foreground">
          支持离线预览、本地 PDF ⇄ Base64
          互转，以及按需调用后端进行字段编辑与签章验签（无服务端持久化）。
        </p>
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <StatusBadge v-if="health && !health.features.writeEnabled" tone="warn"
          >只读模式</StatusBadge
        >
        <Button
          type="button"
          :variant="base64Open ? 'secondary' : 'outline'"
          size="sm"
          :class="base64Open ? 'ring-1 ring-primary/30 text-foreground' : ''"
          :aria-expanded="base64Open"
          aria-controls="base64-drawer"
          @click="setBase64Open(!base64Open)"
        >
          <ArrowLeftRight class="size-3.5" />
          PDF ⇄ Base64
        </Button>
        <input
          ref="fileInput"
          type="file"
          accept="application/pdf,.pdf"
          class="sr-only"
          @change="onFileSelected"
        />
        <Button
          type="button"
          variant="default"
          size="sm"
          :disabled="busy || inspecting"
          @click="triggerFilePick"
        >
          <Upload class="size-3.5" />
          {{ currentSnapshot ? "打开其他 PDF" : "选择本地 PDF" }}
        </Button>
      </div>
    </header>

    <div
      class="relative min-w-0 overflow-hidden rounded-xl border bg-card shadow-xs transition-colors duration-150"
      :class="dragging ? 'border-primary ring-2 ring-primary/25' : 'border-border'"
      v-on="dropHandlers"
    >
      <div
        v-if="dragging"
        class="pointer-events-none absolute inset-0 z-20 flex flex-col items-center justify-center bg-card/90 backdrop-blur-[2px]"
        aria-hidden="true"
      >
        <div
          class="flex flex-col items-center gap-2 rounded-xl border-2 border-dashed border-primary bg-primary/5 px-8 py-6 text-center"
        >
          <Upload class="size-7 text-primary" />
          <p class="text-sm font-medium text-foreground">
            {{
              base64Open
                ? "松开鼠标以本地预览并编码为 Base64"
                : currentSnapshot
                  ? "松开鼠标以打开新的 PDF 文件"
                  : "松开鼠标以载入本地 PDF 文件"
            }}
          </p>
          <p class="text-xs text-muted-foreground">
            {{
              base64Open
                ? "仅在浏览器本地处理（不上传服务端），单个 PDF 上限 8 MiB"
                : "单个 PDF 文件，上限 25 MiB"
            }}
          </p>
        </div>
      </div>

      <div
        v-if="currentSnapshot"
        class="flex flex-wrap items-center justify-between gap-3 border-b border-border bg-card px-4 py-3.5"
      >
        <div class="flex flex-wrap items-center gap-2">
          <h2 class="text-base font-semibold text-foreground break-words">
            {{ currentSnapshot.filename }}
          </h2>
          <StatusBadge v-if="currentSnapshot.kind === 'SIGNED'" tone="ok">已验签</StatusBadge>
          <StatusBadge v-else-if="inspected?.hasSignature" tone="warn">检测到签名</StatusBadge>
          <StatusBadge v-else-if="currentSnapshot.kind === 'EDITED'" tone="ok">已编辑</StatusBadge>
          <StatusBadge v-else-if="currentSnapshot.kind === 'LOCAL_PREVIEW'" tone="ok">
            仅本地预览
          </StatusBadge>
          <StatusBadge v-else>本地原件</StatusBadge>
          <small class="text-xs text-muted-foreground">
            {{ inspected ? `${inspected.format} · ` : "" }}
            {{ currentSnapshot.pageCount ? `${currentSnapshot.pageCount} 页 · ` : "" }}
            {{ formatBytes(currentSnapshot.bytes.byteLength) }}
          </small>
        </div>

        <div class="flex flex-wrap items-center gap-2">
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
      </div>

      <div v-if="currentSnapshot || base64Open" class="reading-layout">
        <PdfPreview
          v-if="currentSnapshot"
          :key="currentSnapshot.key"
          :snapshot-key="currentSnapshot.key"
          :bytes="currentSnapshot.bytes"
          :page-number="page"
          :page-count="currentSnapshot.pageCount"
          :xfa-format="inspected?.format === 'XFA' || inspected?.format === 'HYBRID_XFA'"
          :markers="displayedMarkers"
          :active-field="active"
          :placement="displayedPlacement"
          :placement-enabled="
            !base64Open && tab === 'signing' && supportsPlacement && !busy && !inspecting && !dirty
          "
          :stream-highlight="displayedStreamHighlight"
          :stream-hover="displayedStreamHover"
          :stream-events="streamSyncEnabled ? currentPageStreamEvents : undefined"
          :stream-sync-enabled="streamSyncEnabled"
          :stream-scroll-token="streamScrollToken"
          @loaded="handlePreviewLoaded"
          @placement="signaturePlacement = $event"
          @page="page = $event"
          @field="selectField"
          @stream-hover="handleHoverStreamEvent"
          @stream-select="handlePreviewSelectStreamEvent"
        />
        <div
          v-else
          class="flex min-h-[24rem] flex-col items-center justify-center gap-3 bg-muted/40 px-6 py-16 text-center text-muted-foreground"
        >
          <FileText class="size-9 stroke-[1.5] opacity-45" />
          <p class="max-w-sm text-sm">
            在右侧粘贴 Base64 解码，或选择 / 拖入本地 PDF 后，将在此实时离线预览。
          </p>
        </div>

        <Base64Drawer
          v-if="base64Open"
          ref="base64Drawer"
          class="details min-w-0 border-l border-border"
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
        <Tabs
          v-else-if="currentSnapshot && inspected"
          :model-value="tab"
          activation-mode="manual"
          :unmount-on-hide="false"
          class="details min-w-0 border-l border-border bg-card"
          @update:model-value="
            (value) => {
              tab = String(value);
            }
          "
        >
          <div class="border-b border-border p-2.5">
            <TabsList aria-label="文档详情">
              <TabsTrigger value="fields" class="gap-1 px-2 text-xs">
                <SlidersHorizontal class="size-3.5" />
                字段
              </TabsTrigger>
              <TabsTrigger value="signing" class="gap-1 px-2 text-xs">
                <Stamp class="size-3.5" />
                签章与验签
              </TabsTrigger>
              <TabsTrigger value="stream" class="gap-1 px-2 text-xs">
                <Code2 class="size-3.5" />
                数据流
              </TabsTrigger>
            </TabsList>
          </div>
          <TabsContent value="fields" class="detail-panel p-3.5">
            <FieldEditor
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
          <TabsContent value="signing" class="detail-panel p-3.5">
            <SigningPanel
              :snapshot-key="currentSnapshot.key"
              :bytes="currentSnapshot.bytes"
              :filename="currentSnapshot.filename"
              :inspected="inspected"
              :signed-by-workbench="currentSnapshot.kind === 'SIGNED'"
              :enabled="health?.features.signingEnabled === true"
              :blocked="busy || inspecting"
              :unsaved="dirty"
              :placement="supportsPlacement ? signaturePlacement : undefined"
              @submitting="busy = $event"
              @signed="handleSigned"
            />
          </TabsContent>
          <TabsContent value="stream" class="detail-panel p-3.5">
            <p v-if="dynamicXfa" class="text-xs text-muted-foreground">
              动态 XFA 页面由表单模板和数据生成，此视图仅适用于标准 PDF 页面内容流。
            </p>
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
              @update:keyword="streamKeyword = $event"
              @retry="retryStream"
              @select="handleSelectStreamEvent"
              @hover="handleHoverStreamEvent"
              @jump-page="page = $event"
            />
          </TabsContent>
        </Tabs>
        <div
          v-else-if="currentSnapshot"
          class="details flex min-w-0 flex-col items-start justify-center gap-3 border-l border-border bg-card p-6"
        >
          <StatusBadge tone="ok">仅本地预览</StatusBadge>
          <h3 class="text-sm font-semibold text-foreground">尚未上传服务端解析</h3>
          <p class="text-xs leading-relaxed text-muted-foreground">
            当前 PDF 仅在浏览器内存中离线渲染。如需识别 AcroForm
            字段、修改表单值或执行签章与验签，请按需触发解析。
          </p>
          <div class="flex flex-wrap items-center gap-2 pt-1">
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

      <p
        v-else-if="inspecting"
        class="px-6 py-16 text-center text-sm text-muted-foreground"
        role="status"
      >
        正在解析本地 PDF…
      </p>
      <div
        v-else
        class="flex flex-col items-center justify-center gap-3 px-6 py-16 text-center text-muted-foreground"
      >
        <FileText class="size-9 stroke-[1.5] opacity-45" />
        <p class="max-w-md text-sm">
          点击选择或直接拖入一份本地 PDF（≤ 25 MiB）开始离线预览、编辑 AcroForm 字段与签章验签，
          或打开 PDF ⇄ Base64 工具进行纯本地互转与预览。
        </p>
        <div class="flex flex-wrap items-center justify-center gap-2">
          <Button
            type="button"
            variant="default"
            size="sm"
            :disabled="busy || inspecting"
            @click="triggerFilePick"
          >
            <Upload class="size-3.5" />
            选择本地 PDF
          </Button>
          <Button type="button" variant="outline" size="sm" @click="setBase64Open(true)">
            <ArrowLeftRight class="size-3.5" />
            打开 PDF ⇄ Base64
          </Button>
        </div>
      </div>
    </div>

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
        <div class="space-y-1.5">
          <AlertDialogTitle class="text-base font-semibold text-foreground">
            {{ confirmation?.title }}
          </AlertDialogTitle>
          <AlertDialogDescription class="text-sm text-muted-foreground">
            {{ confirmation?.description }}
          </AlertDialogDescription>
        </div>
        <div class="flex justify-end gap-2">
          <AlertDialogCancel as-child>
            <Button type="button" variant="outline" size="sm">继续编辑</Button>
          </AlertDialogCancel>
          <Button type="button" variant="default" size="sm" @click="closeDialog(true)">
            确认放弃
          </Button>
        </div>
      </AlertDialogContent>
    </AlertDialog>
  </section>
</template>

<style scoped>
/* 右列定宽：避免滚动条显隐或内容高度变化导致列宽浮动，
   进而连带 TabsList 宽度、flex-1 trigger 宽度与 TabsIndicator 测量值重排。 */
.reading-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 26rem;
  align-items: start;
}

.detail-panel {
  max-height: 74vh;
  overflow: auto;
  scrollbar-gutter: stable;
}

@media (max-width: 960px) {
  .reading-layout {
    grid-template-columns: minmax(0, 1fr);
  }
  .details {
    border-left: 0;
    border-top: 1px solid var(--border);
  }
}
</style>
