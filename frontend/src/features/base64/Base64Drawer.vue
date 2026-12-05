<script setup lang="ts">
import {
  Check,
  Copy,
  Download,
  FileCode2,
  FileDown,
  FileSearch,
  Trash2,
  Upload,
  X,
} from "@lucide/vue";
import { computed, onMounted, onUnmounted, ref } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { toast } from "@/components/ui/toast";
import { decodePdf, encodePdf, maxInputLength, maxPdfBytes } from "./pdfBase64";

const props = defineProps<{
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

const fileInput = ref<HTMLInputElement | null>(null);
const textInput = ref<HTMLTextAreaElement | null>(null);
const hasText = ref(false);
const dataUrl = ref(false);
const reading = ref(false);
const copied = ref(false);
let reader: FileReader | null = null;
let copyTimer: number | undefined;
let revision = 0;

const hasDocument = computed(() => Boolean(props.bytes && props.bytes.byteLength > 0));
const currentTooLarge = computed(() => (props.bytes?.byteLength ?? 0) > maxPdfBytes);
const canEncodeCurrent = computed(
  () => hasDocument.value && !currentTooLarge.value && !reading.value && !props.busy,
);

function resetTransient() {
  revision++;
  reader?.abort();
  reader = null;
  reading.value = false;
  copied.value = false;
  window.clearTimeout(copyTimer);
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
  if (input) {
    input.value = "";
  }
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
  resetTransient();
  const current = new FileReader();
  const outputDataUrl = dataUrl.value;
  reader = current;
  reading.value = true;
  current.onload = () => {
    if (reader !== current) return;
    reader = null;
    reading.value = false;
    if (!(current.result instanceof ArrayBuffer) || !textInput.value) {
      toast.error("无法读取 PDF 文件。");
      return;
    }
    try {
      const bytes = new Uint8Array(current.result);
      textInput.value.value = encodePdf(bytes, outputDataUrl);
      hasText.value = true;
      emit("loaded-local", { bytes, filename: file.name });
      toast.success(`已编码 ${formatBytes(file.size)} 字节并在左侧预览。`);
    } catch (issue) {
      toast.error(message(issue, "无法编码 PDF 文件。"));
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
  if (!textInput.value) return;

  resetTransient();
  try {
    textInput.value.value = encodePdf(bytes, dataUrl.value);
    hasText.value = true;
    toast.success(`已编码当前 PDF（${formatBytes(bytes.byteLength)} 字节）。`);
  } catch (issue) {
    toast.error(message(issue, "无法编码当前 PDF。"));
  }
}

function decodeText() {
  if (reading.value || props.busy) return;
  resetTransient();
  let bytes: Uint8Array<ArrayBuffer>;
  try {
    bytes = decodePdf(textInput.value?.value ?? "");
  } catch (issue) {
    toast.error(message(issue, "无法解码 Base64 文本。"));
    return;
  }

  guardReplace("放弃未应用的修改？", "解码 Base64 预览新 PDF 后，当前字段草稿将被清空。", () => {
    emit("loaded-local", { bytes, filename: "decoded.pdf" });
    toast.success(`已解码 ${formatBytes(bytes.byteLength)} 字节，已在左侧预览。`);
  });
}

function textChanged() {
  resetTransient();
  const input = textInput.value;
  if (input && input.textLength > maxInputLength) {
    input.value = "";
    toast.error("Base64 文本超过输入上限。");
  }
  hasText.value = !!input?.textLength;
}

function checkPaste(event: ClipboardEvent) {
  const input = textInput.value;
  const pastedLength = event.clipboardData?.getData("text/plain").length;
  if (
    input &&
    pastedLength &&
    input.textLength - (input.selectionEnd - input.selectionStart) + pastedLength > maxInputLength
  ) {
    event.preventDefault();
    toast.error("粘贴后的 Base64 文本将超过输入上限。");
  }
}

async function copyText() {
  const input = textInput.value;
  if (!input?.textLength) return;
  const current = revision;
  try {
    await navigator.clipboard.writeText(input.value);
    if (current === revision) {
      toast.success("已复制到剪贴板。");
      copied.value = true;
      window.clearTimeout(copyTimer);
      copyTimer = window.setTimeout(() => {
        copied.value = false;
      }, 1800);
    }
  } catch {
    if (current === revision) {
      input.focus();
      input.select();
      toast.info("已选中文本，请使用系统复制快捷键。");
    }
  }
}

function clearText() {
  resetTransient();
  if (fileInput.value) {
    fileInput.value.value = "";
  }
  if (textInput.value) {
    textInput.value.value = "";
  }
  hasText.value = false;
}

function message(issue: unknown, fallback: string): string {
  return issue instanceof Error && issue.constructor === Error ? issue.message : fallback;
}

function formatBytes(bytes: number): string {
  return bytes.toLocaleString("zh-CN");
}

defineExpose({ loadLocalFileForEncode, clearText });

onMounted(() => window.addEventListener("pagehide", clearText));
onUnmounted(() => {
  window.removeEventListener("pagehide", clearText);
  clearText();
});
</script>

<template>
  <aside
    id="base64-drawer"
    class="flex min-w-0 flex-col bg-card"
    aria-labelledby="base64-drawer-title"
  >
    <header class="flex items-start justify-between gap-2 border-b border-border px-3.5 py-3">
      <div class="min-w-0 space-y-1">
        <div class="flex flex-wrap items-center gap-2">
          <h2 id="base64-drawer-title" class="text-sm font-semibold tracking-tight text-foreground">
            本地 PDF ⇄ Base64
          </h2>
          <StatusBadge tone="ok">仅在浏览器处理</StatusBadge>
        </div>
        <p class="text-xs text-muted-foreground">
          支持纯 Base64 与 PDF Data URL（上限 8 MiB），互转时可在左侧实时预览。
        </p>
      </div>
      <Button
        type="button"
        variant="ghost"
        size="icon"
        class="size-7 shrink-0"
        aria-label="关闭 Base64 抽屉"
        @click="emit('close')"
      >
        <X class="size-4" />
      </Button>
    </header>

    <div class="drawer-body space-y-3.5 p-3.5">
      <div class="space-y-2.5 rounded-lg border border-dashed border-border/90 bg-muted/40 p-3">
        <input
          ref="fileInput"
          type="file"
          accept="application/pdf,.pdf"
          aria-label="选择本地 PDF 文件用于 Base64 编码"
          class="sr-only"
          @change="fileChanged"
        />

        <div class="flex flex-wrap items-center gap-2">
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
          class="truncate text-xs text-muted-foreground"
          :title="filename"
        >
          当前预览：<span class="font-medium text-foreground">{{ filename }}</span> （{{
            formatBytes(bytes?.byteLength ?? 0)
          }}
          字节）
        </p>
        <p v-else class="text-xs text-muted-foreground">
          点击选择或拖入 PDF（≤ 8 MiB），即可本地预览并生成 Base64。
        </p>
        <p v-if="currentTooLarge" class="text-xs text-amber-700" role="status">
          当前 PDF 超过 8 MiB，无法在浏览器内编码为 Base64；可另选较小文件。
        </p>

        <label
          class="inline-flex cursor-pointer items-center gap-2 text-xs text-foreground select-none"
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

      <div class="grid gap-1.5">
        <div class="flex items-center justify-between gap-2">
          <label for="base64-text" class="text-xs font-medium text-foreground">Base64 文本</label>
          <div class="flex items-center gap-1">
            <Button type="button" variant="ghost" size="xs" :disabled="!hasText" @click="copyText">
              <Check v-if="copied" class="size-3.5 text-emerald-600" />
              <Copy v-else class="size-3.5" />
              {{ copied ? "已复制" : "复制" }}
            </Button>
            <Button
              type="button"
              variant="ghost"
              size="xs"
              :disabled="!hasText && !reading"
              @click="clearText"
            >
              <Trash2 class="size-3.5" />
              清空
            </Button>
          </div>
        </div>
        <textarea
          id="base64-text"
          ref="textInput"
          rows="10"
          spellcheck="false"
          autocomplete="off"
          autocapitalize="off"
          wrap="off"
          placeholder="在此粘贴纯 Base64 或 data:application/pdf;base64,… 文本，或点击上方编码当前 PDF"
          class="w-full min-w-0 resize-y rounded-lg border border-input bg-muted/35 p-2.5 font-mono text-xs text-foreground shadow-2xs transition-[border-color,box-shadow,background-color] duration-150 focus:bg-card focus:outline-none focus:ring-2 focus:ring-ring/60"
          @input="textChanged"
          @paste="checkPaste"
        ></textarea>
      </div>

      <div class="flex flex-wrap items-center gap-2">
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
        class="space-y-2 rounded-lg border border-border bg-muted/35 p-3"
      >
        <p class="text-xs text-muted-foreground">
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
          class="rounded-lg border border-border bg-muted/50 px-3 py-2 text-xs text-muted-foreground"
          role="status"
        >
          正在读取本地 PDF 文件…
        </p>
      </Transition>
    </div>
  </aside>
</template>

<style scoped>
.drawer-body {
  max-height: 74vh;
  overflow: auto;
}
</style>
