<script setup lang="ts">
import { Download, FileText, RotateCcw, SlidersHorizontal, Stamp, Upload } from "@lucide/vue";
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
import { onBeforeRouteLeave } from "vue-router";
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
import { useFileDrop } from "@/lib/fileDrop";
import FieldEditor from "./FieldEditor.vue";
import PdfPreview from "./PdfPreview.vue";
import SigningPanel from "./SigningPanel.vue";
import {
  api,
  editPdf,
  errorText,
  inspectPdf,
  RequestError,
  type BinaryPdfResult,
  type FieldValue,
  type Health,
  type InspectResult,
  type SignaturePlacement,
} from "./api";

type SnapshotKind = "ORIGINAL" | "EDITED" | "SIGNED";

interface PdfSnapshot {
  key: string;
  filename: string;
  bytes: Uint8Array;
  inspected: InspectResult;
  kind: SnapshotKind;
}

const MAX_BYTES = 25 * 1024 * 1024;
const fileInput = useTemplateRef<HTMLInputElement>("fileInput");

const health = shallowRef<Health>();
const originalSnapshot = shallowRef<PdfSnapshot>();
const currentSnapshot = shallowRef<PdfSnapshot>();
const draft = ref(new Map<string, FieldValue>());
const fieldErrors = ref(new Map<string, string>());
const active = ref<string | null>(null);
const page = ref(1);
const tab = ref("fields");
const busy = ref(false);
const inspecting = ref(false);
const signaturePlacement = shallowRef<SignaturePlacement>();
const confirmation = shallowRef<{
  title: string;
  description: string;
  accept: () => void;
  cancel?: () => void;
}>();
let returnFocus: HTMLElement | null = null;
let inspectRequest: AbortController | undefined;
let snapshotSeq = 0;
const lifetime = new AbortController();

const inspected = computed(() => currentSnapshot.value?.inspected);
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
  if (tab.value !== "signing") return undefined;
  return supportsPlacement.value ? signaturePlacement.value : undefined;
});

function formatBytes(bytes: number) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MiB`;
}

function nextSnapshotKey(sha256: string) {
  snapshotSeq += 1;
  return `${snapshotSeq}-${sha256}`;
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

function resetEditingState() {
  draft.value.clear();
  fieldErrors.value.clear();
  signaturePlacement.value = undefined;
  active.value = null;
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

const { dragging, handlers: dropHandlers } = useFileDrop({
  disabled: () => busy.value || inspecting.value || Boolean(confirmation.value),
  onFile: requestOpenFile,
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
  const copy = new Uint8Array(snapshot.bytes.byteLength);
  copy.set(snapshot.bytes);
  const blob = new Blob([copy], { type: "application/pdf" });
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
  active.value = name;
  tab.value = "fields";
  const index = inspected.value?.fields.findIndex((field) => field.fullName === name) ?? -1;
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
  if (!snapshot || !snapshot.inspected.editable || !dirty.value || busy.value || inspecting.value) {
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
  window.removeEventListener("beforeunload", beforeUnload);
});
</script>

<template>
  <section class="space-y-4 text-foreground">
    <header class="flex flex-wrap items-center justify-between gap-3">
      <div class="space-y-0.5">
        <h1 class="text-xl font-semibold tracking-tight text-foreground">PDF 无状态处理工作台</h1>
        <p class="text-xs text-muted-foreground">
          PDF 仅在浏览器本地预览，后端无数据库、无持久化存储，只负责解析、编辑与签章验签。
        </p>
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <StatusBadge v-if="health && !health.features.writeEnabled" tone="warn"
          >只读模式</StatusBadge
        >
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
            {{ currentSnapshot ? "松开鼠标以打开新的 PDF 文件" : "松开鼠标以载入本地 PDF 文件" }}
          </p>
          <p class="text-xs text-muted-foreground">单个 PDF 文件，上限 25 MiB</p>
        </div>
      </div>
      <div
        v-if="currentSnapshot && inspected"
        class="flex flex-wrap items-center justify-between gap-3 border-b border-border bg-card px-4 py-3.5"
      >
        <div class="flex flex-wrap items-center gap-2">
          <h2 class="text-base font-semibold text-foreground break-words">
            {{ currentSnapshot.filename }}
          </h2>
          <StatusBadge v-if="currentSnapshot.kind === 'SIGNED'" tone="ok">已验签</StatusBadge>
          <StatusBadge v-else-if="inspected.hasSignature" tone="warn">检测到签名</StatusBadge>
          <StatusBadge v-else-if="currentSnapshot.kind === 'EDITED'" tone="ok">已编辑</StatusBadge>
          <StatusBadge v-else>本地原件</StatusBadge>
          <small class="text-xs text-muted-foreground">
            {{ inspected.format }} · {{ inspected.pageCount }} 页 ·
            {{ formatBytes(currentSnapshot.bytes.byteLength) }}
          </small>
        </div>

        <div class="flex flex-wrap items-center gap-2">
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

      <div v-if="currentSnapshot && inspected" class="reading-layout">
        <PdfPreview
          :key="currentSnapshot.key"
          :snapshot-key="currentSnapshot.key"
          :bytes="currentSnapshot.bytes"
          :page-number="page"
          :page-count="inspected.pageCount"
          :markers="markers"
          :active-field="active"
          :placement="displayedPlacement"
          :placement-enabled="
            tab === 'signing' && supportsPlacement && !busy && !inspecting && !dirty
          "
          @placement="signaturePlacement = $event"
          @page="page = $event"
          @field="selectField"
        />
        <Tabs
          :model-value="tab"
          class="details min-w-0 border-l border-border bg-card"
          @update:model-value="
            (value) => {
              tab = String(value);
            }
          "
        >
          <div class="border-b border-border p-2.5">
            <TabsList aria-label="文档详情">
              <TabsTrigger value="fields">
                <SlidersHorizontal class="size-3.5" />
                字段
              </TabsTrigger>
              <TabsTrigger value="signing">
                <Stamp class="size-3.5" />
                签章与验签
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
              v-if="tab === 'signing'"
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
        </Tabs>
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
          点击选择或直接拖入一份本地 PDF（≤ 25 MiB）开始离线预览、解析与编辑 AcroForm
          字段，或执行签章与验签。
        </p>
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
.reading-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(19rem, 25rem);
  align-items: start;
}

.detail-panel {
  max-height: 74vh;
  overflow: auto;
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
