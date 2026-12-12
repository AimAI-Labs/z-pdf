<script setup lang="ts">
import { Download, FileCode2, FileDown, FileSearch, Upload, X } from "@lucide/vue";
import {
  DialogClose,
  DialogContent,
  DialogOverlay,
  DialogPortal,
  DialogRoot,
  DialogTitle,
  SplitterGroup,
  SplitterPanel,
  SplitterResizeHandle,
} from "reka-ui";
import { computed, onMounted, onUnmounted, ref, useTemplateRef } from "vue";
import FileDropOverlay from "@/components/shared/FileDropOverlay.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { toast } from "@/components/ui/toast";
import { useFileDrop } from "@/lib/fileDrop";
import { formatByteCount as formatBytes } from "@/lib/format";
import Base64TextEditor from "./Base64TextEditor.vue";
import { decodePdf, encodePdf, maxPdfBytes } from "./pdfBase64";

const props = defineProps<{
  open: boolean;
  filename?: string;
  bytes?: Uint8Array;
  inspected?: boolean;
  busy?: boolean;
  confirmReplace?: (title: string, description: string, accept: () => void) => void;
}>();

const emit = defineEmits<{
  close: [];
  "loaded-local": [payload: { bytes: Uint8Array; filename: string }];
  inspect: [];
  download: [];
}>();

const fileInput = useTemplateRef<HTMLInputElement>("fileInput");
const textEditor = useTemplateRef<InstanceType<typeof Base64TextEditor>>("textEditor");

const dataUrl = ref(false);
const reading = ref(false);

let reader: FileReader | null = null;

const hasDocument = computed(() => Boolean(props.bytes && props.bytes.byteLength > 0));
const currentTooLarge = computed(() => (props.bytes?.byteLength ?? 0) > maxPdfBytes);
const canEncodeCurrent = computed(
  () => hasDocument.value && !currentTooLarge.value && !reading.value && !props.busy,
);

const { dragging, handlers: dropHandlers } = useFileDrop({
  disabled: () => !props.open || reading.value || Boolean(props.busy),
  onFile: (file) => loadLocalFileForEncode(file),
  onError: (msg) => toast.error(msg),
});

function abortPendingRead() {
  reader?.abort();
  reader = null;
  reading.value = false;
  textEditor.value?.resetCopyState();
}

function clearFileSelection() {
  if (fileInput.value) {
    fileInput.value.value = "";
  }
}

function guardReplace(title: string, description: string, accept: () => void) {
  if (props.confirmReplace) {
    props.confirmReplace(title, description, accept);
  } else {
    accept();
  }
}

function triggerFilePick() {
  if (reading.value || props.busy) return;
  fileInput.value?.click();
}

function fileChanged() {
  const input = fileInput.value;
  const file = input?.files?.[0];
  clearFileSelection();
  if (!file) return;
  loadLocalFileForEncode(file);
}

function loadLocalFileForEncode(file: File) {
  if (reading.value || props.busy) return;
  if (file.size === 0) {
    toast.error("请选择非空的 PDF 文件。");
    return;
  }
  if (file.size > maxPdfBytes) {
    toast.error("PDF 文件超过 8 MiB，无法在本地编码为 Base64。");
    return;
  }
  guardReplace(
    "放弃未应用的修改？",
    "以纯本地模式预览并编码新 PDF 后，当前字段草稿将被清空。",
    () => readAndEncodeFile(file),
  );
}

function readAndEncodeFile(file: File) {
  abortPendingRead();
  const current = new FileReader();
  const outputDataUrl = dataUrl.value;
  reader = current;
  reading.value = true;
  current.onload = () => {
    if (reader !== current) return;
    reader = null;
    reading.value = false;
    if (!(current.result instanceof ArrayBuffer)) {
      toast.error("无法读取 PDF 文件。");
      return;
    }
    try {
      const bytes = new Uint8Array(current.result);
      textEditor.value?.setText(encodePdf(bytes, outputDataUrl));
      emit("loaded-local", { bytes, filename: file.name });
      toast.success(`已编码 ${formatBytes(file.size)} 字节并在左侧预览。`);
    } catch (issue) {
      toast.error(errorMessage(issue, "无法编码 PDF 文件。"));
    }
  };
  current.onerror = () => {
    if (reader === current) {
      reader = null;
      reading.value = false;
      toast.error("无法读取 PDF 文件。");
    }
  };
  try {
    current.readAsArrayBuffer(file);
  } catch {
    reader = null;
    reading.value = false;
    toast.error("无法读取 PDF 文件。");
  }
}

function encodeCurrent() {
  const bytes = props.bytes;
  if (!bytes?.byteLength) {
    toast.error("当前尚未加载可编码的 PDF 文件。");
    return;
  }
  if (bytes.byteLength > maxPdfBytes) {
    toast.error("当前 PDF 超过 8 MiB，无法在本地编码为 Base64。");
    return;
  }

  abortPendingRead();
  try {
    textEditor.value?.setText(encodePdf(bytes, dataUrl.value));
    toast.success(`已编码当前 PDF（${formatBytes(bytes.byteLength)} 字节）。`);
  } catch (issue) {
    toast.error(errorMessage(issue, "无法编码当前 PDF。"));
  }
}

function decodeText() {
  if (reading.value || props.busy) return;
  abortPendingRead();
  let bytes: Uint8Array<ArrayBuffer>;
  try {
    bytes = decodePdf(textEditor.value?.getText() ?? "");
  } catch (issue) {
    toast.error(errorMessage(issue, "无法解码 Base64 文本。"));
    return;
  }

  guardReplace("放弃未应用的修改？", "解码 Base64 预览新 PDF 后，当前字段草稿将被清空。", () => {
    emit("loaded-local", { bytes, filename: "decoded.pdf" });
    toast.success(`已解码 ${formatBytes(bytes.byteLength)} 字节，已在左侧预览。`);
  });
}

function clearText() {
  abortPendingRead();
  clearFileSelection();
  textEditor.value?.clear();
}

function handleEditorClear() {
  abortPendingRead();
  clearFileSelection();
}

function handleInteractOutside(event: Event) {
  const target = event.target as Element | null;
  if (target?.closest('[role="alertdialog"]')) {
    event.preventDefault();
  }
}

function errorMessage(issue: unknown, fallback: string): string {
  return issue instanceof Error && issue.constructor === Error ? issue.message : fallback;
}

defineExpose({ loadLocalFileForEncode, clearText });

onMounted(() => window.addEventListener("pagehide", clearText));
onUnmounted(() => {
  window.removeEventListener("pagehide", clearText);
  clearText();
});
</script>

<template>
  <DialogRoot
    :open="open"
    @update:open="
      (nextOpen) => {
        if (!nextOpen) emit('close');
      }
    "
  >
    <DialogPortal>
      <DialogOverlay
        class="fixed inset-0 z-50 bg-black/40 motion-safe:data-[state=open]:animate-in motion-safe:data-[state=closed]:animate-out motion-safe:fade-in-0 motion-safe:fade-out-0 motion-safe:duration-200"
      />
      <DialogContent
        id="base64-drawer"
        :aria-describedby="undefined"
        class="group/drawer pointer-events-none! fixed inset-0 z-50 outline-none motion-safe:data-[state=closed]:animate-out motion-safe:fade-out-0 motion-safe:duration-200"
        @interact-outside="handleInteractOutside"
      >
        <SplitterGroup
          direction="horizontal"
          auto-save-id="zpdf.workbench.base64DrawerWidth"
          class="h-full"
        >
          <SplitterPanel :default-size="58" :min-size="10" :max-size="68" class="max-md:hidden" />
          <SplitterResizeHandle
            aria-label="调整 Base64 抽屉宽度"
            class="peer/handle pointer-events-auto relative z-10 -mr-1 w-2 touch-none cursor-col-resize outline-none max-md:hidden"
          />
          <SplitterPanel
            :default-size="42"
            :min-size="32"
            :max-size="90"
            class="relative before:pointer-events-none before:absolute before:inset-y-0 before:left-0 before:z-10 before:w-px before:transition-colors before:duration-150 peer-hover/handle:before:bg-foreground/30 peer-data-[state=drag]/handle:before:bg-foreground/45 motion-safe:group-data-[state=open]/drawer:animate-in motion-safe:group-data-[state=closed]/drawer:animate-out motion-safe:slide-in-from-right-full motion-safe:slide-out-to-right-full motion-safe:duration-200 max-md:flex-[1_1_0%]!"
          >
            <aside
              class="pointer-events-auto relative flex h-full min-h-0 min-w-0 flex-col bg-card shadow-2xl"
              aria-labelledby="base64-drawer-title"
              v-on="dropHandlers"
            >
              <FileDropOverlay
                :visible="dragging"
                compact
                title="松开鼠标以本地预览并编码为 Base64"
                description="仅在浏览器本地处理（不上传服务端），单个 PDF 上限 8 MiB"
              />

              <header
                class="shrink-0 flex items-start justify-between gap-2 border-b border-foreground/[0.06] px-4 py-3"
              >
                <div class="min-w-0 space-y-1">
                  <div class="flex flex-wrap items-center gap-2">
                    <DialogTitle
                      id="base64-drawer-title"
                      class="text-[15px] font-semibold tracking-[-0.016em] text-foreground"
                    >
                      本地 PDF ⇄ Base64
                    </DialogTitle>
                    <StatusBadge tone="ok">仅在浏览器处理</StatusBadge>
                  </div>
                  <p class="text-[12px] leading-relaxed text-muted-foreground">
                    支持纯 Base64 与 PDF Data URL（上限 8 MiB），互转时可在工作台实时预览。
                  </p>
                </div>
                <DialogClose as-child>
                  <Button
                    type="button"
                    variant="ghost"
                    size="icon"
                    class="size-11 shrink-0 sm:size-7"
                    aria-label="关闭 Base64 抽屉"
                  >
                    <X class="size-4" />
                  </Button>
                </DialogClose>
              </header>

              <div
                class="drawer-body flex min-h-0 flex-1 flex-col gap-3.5 overflow-y-auto overscroll-contain p-3 sm:p-4"
              >
                <div
                  class="shrink-0 space-y-3 rounded-md border border-dashed border-input bg-background p-3.5"
                >
                  <input
                    ref="fileInput"
                    type="file"
                    accept="application/pdf,.pdf"
                    aria-label="选择本地 PDF 文件用于 Base64 编码"
                    class="sr-only"
                    @change="fileChanged"
                  />

                  <div
                    class="flex flex-wrap items-center gap-2 max-sm:[&>button]:min-h-11 max-sm:[&>button]:flex-1"
                  >
                    <Button
                      type="button"
                      variant="outline"
                      size="sm"
                      :disabled="reading || busy"
                      @click="triggerFilePick"
                    >
                      <Upload class="size-3.5" />
                      选择本地 PDF
                    </Button>
                    <Button
                      type="button"
                      variant="default"
                      size="sm"
                      :disabled="!canEncodeCurrent"
                      @click="encodeCurrent"
                    >
                      <FileCode2 class="size-3.5" />
                      编码当前 PDF
                    </Button>
                  </div>

                  <p
                    v-if="hasDocument && filename"
                    class="truncate text-[12px] text-muted-foreground"
                    :title="filename"
                  >
                    当前预览：<span class="font-semibold text-foreground">{{ filename }}</span> （{{
                      formatBytes(bytes?.byteLength ?? 0)
                    }}
                    字节）
                  </p>
                  <p v-else class="text-[12px] text-muted-foreground">
                    点击选择或拖入 PDF（≤ 8 MiB），即可本地预览并生成 Base64。
                  </p>
                  <p
                    v-if="currentTooLarge"
                    class="text-[12px] text-amber-800 dark:text-amber-300"
                    role="status"
                  >
                    当前 PDF 超过 8 MiB，无法在浏览器内编码为 Base64；可另选较小文件。
                  </p>

                  <label
                    class="inline-flex cursor-pointer items-center gap-2 text-[12px] text-foreground select-none"
                  >
                    <input
                      v-model="dataUrl"
                      type="checkbox"
                      :disabled="reading"
                      class="size-3.5 rounded border-input accent-primary transition-colors"
                    />
                    输出 PDF Data URL（data:application/pdf;base64,）
                  </label>
                </div>

                <Base64TextEditor
                  ref="textEditor"
                  :open="open"
                  :reading="reading"
                  @user-edit="abortPendingRead"
                  @clear="handleEditorClear"
                />

                <div
                  class="flex shrink-0 flex-wrap items-center gap-2 max-sm:[&>button]:min-h-11 max-sm:[&>button]:flex-1"
                >
                  <Button
                    type="button"
                    variant="default"
                    size="sm"
                    :disabled="reading || busy"
                    @click="decodeText"
                  >
                    <FileDown class="size-3.5" />
                    解码并预览 PDF
                  </Button>
                  <Button
                    v-if="hasDocument"
                    type="button"
                    variant="outline"
                    size="sm"
                    :disabled="reading || busy"
                    @click="emit('download')"
                  >
                    <Download class="size-3.5" />
                    保存 PDF
                  </Button>
                </div>

                <div
                  v-if="hasDocument && !inspected"
                  class="shrink-0 space-y-2.5 rounded-md border border-foreground/[0.08] bg-background p-3.5"
                >
                  <p class="text-[12px] leading-relaxed text-muted-foreground">
                    当前 PDF 仅在浏览器本地预览，尚未上传服务端。如需编辑 AcroForm
                    字段或签章验签，可按需解析。
                  </p>
                  <Button
                    type="button"
                    variant="secondary"
                    size="sm"
                    :disabled="reading || busy"
                    @click="emit('inspect')"
                  >
                    <FileSearch class="size-3.5" />
                    解析字段与签章
                  </Button>
                </div>

                <Transition name="fade-soft">
                  <p
                    v-if="reading"
                    class="shrink-0 rounded-md border border-foreground/[0.08] bg-background px-3 py-2 text-[12px] text-muted-foreground"
                    role="status"
                  >
                    正在读取本地 PDF 文件…
                  </p>
                </Transition>
              </div>
            </aside>
          </SplitterPanel>
        </SplitterGroup>
      </DialogContent>
    </DialogPortal>
  </DialogRoot>
</template>

<style scoped>
.drawer-body {
  overscroll-behavior: contain;
  scrollbar-gutter: stable;
}
</style>
