<script setup lang="ts">
import { Check, Copy, Download, FileCode2, FileDown, Trash2, Upload } from "@lucide/vue";
import { onMounted, onUnmounted, ref, shallowRef } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button, buttonVariants } from "@/components/ui/button";
import { toast } from "@/components/ui/toast";
import { useFileDrop } from "@/lib/fileDrop";
import { decodePdf, encodePdf, maxInputLength, maxPdfBytes } from "./pdfBase64";

const fileInput = ref<HTMLInputElement | null>(null);
const textInput = ref<HTMLTextAreaElement | null>(null);
const selectedFile = shallowRef<File | null>(null);
const hasText = ref(false);
const dataUrl = ref(false);
const reading = ref(false);
const copied = ref(false);
const downloadUrl = ref("");
let reader: FileReader | null = null;
let copyTimer: number | undefined;
let revision = 0;

function resetResult() {
  revision++;
  reader?.abort();
  reader = null;
  reading.value = false;
  copied.value = false;
  window.clearTimeout(copyTimer);
  if (downloadUrl.value) {
    URL.revokeObjectURL(downloadUrl.value);
    downloadUrl.value = "";
  }
}

function triggerFilePick() {
  if (reading.value) return;
  fileInput.value?.click();
}

function selectFile(file: File) {
  if (file.size === 0) {
    toast.error("请选择非空的 PDF 文件。");
    return;
  }
  if (file.size > maxPdfBytes) {
    toast.error("PDF 文件超过 8 MiB。");
    return;
  }
  resetResult();
  selectedFile.value = file;
}

function fileChanged() {
  const input = fileInput.value;
  const file = input?.files?.[0];
  if (input) {
    input.value = "";
  }
  if (!file) return;
  selectFile(file);
}

const { dragging, handlers: dropHandlers } = useFileDrop({
  disabled: () => reading.value,
  onFile: (file) => {
    if (fileInput.value) {
      fileInput.value.value = "";
    }
    selectFile(file);
  },
  onError: (issue) => {
    toast.error(issue);
  },
});

function textChanged() {
  resetResult();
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

function encodeFile() {
  resetResult();
  const file = selectedFile.value;
  if (!file?.size) {
    toast.error("请选择非空的 PDF 文件。");
    return;
  }
  if (file.size > maxPdfBytes) {
    toast.error("PDF 文件超过 8 MiB。");
    return;
  }

  const current = new FileReader();
  const outputDataUrl = dataUrl.value;
  reader = current;
  reading.value = true;
  current.onload = () => {
    if (reader !== current) {
      return;
    }
    reader = null;
    reading.value = false;
    if (!(current.result instanceof ArrayBuffer) || !textInput.value) {
      toast.error("无法读取 PDF 文件。");
      return;
    }
    try {
      textInput.value.value = encodePdf(new Uint8Array(current.result), outputDataUrl);
      hasText.value = true;
      toast.success(`已编码 ${formatBytes(file.size)} 字节。`);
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

function decodeText() {
  resetResult();
  try {
    const bytes = decodePdf(textInput.value?.value ?? "");
    downloadUrl.value = URL.createObjectURL(new Blob([bytes], { type: "application/pdf" }));
    toast.success(`已解码 ${formatBytes(bytes.length)} 字节，可保存 PDF。`);
  } catch (issue) {
    toast.error(message(issue, "无法解码 Base64 文本。"));
  }
}

async function copyText() {
  const input = textInput.value;
  if (!input?.textLength) {
    return;
  }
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

function message(issue: unknown, fallback: string): string {
  return issue instanceof Error && issue.constructor === Error ? issue.message : fallback;
}

function formatBytes(bytes: number): string {
  return bytes.toLocaleString("zh-CN");
}

function clear() {
  resetResult();
  if (fileInput.value) {
    fileInput.value.value = "";
  }
  if (textInput.value) {
    textInput.value.value = "";
  }
  selectedFile.value = null;
  hasText.value = false;
}

onMounted(() => window.addEventListener("pagehide", clear));
onUnmounted(() => {
  window.removeEventListener("pagehide", clear);
  clear();
});
</script>

<template>
  <section
    class="relative grid gap-4 overflow-hidden rounded-xl border bg-card p-6 shadow-xs transition-colors duration-150"
    :class="dragging ? 'border-primary ring-2 ring-primary/25' : 'border-border'"
    aria-labelledby="base64-title"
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
        <p class="text-sm font-medium text-foreground">松开鼠标以选择本地 PDF 文件</p>
        <p class="text-xs text-muted-foreground">单个 PDF 文件，上限 8 MiB</p>
      </div>
    </div>

    <header class="flex flex-wrap items-center justify-between gap-3">
      <div class="space-y-1">
        <h1 id="base64-title" class="text-lg font-semibold tracking-tight text-foreground">
          本地 PDF ⇄ Base64 工具
        </h1>
        <p class="text-sm text-muted-foreground">
          支持纯 Base64 和 PDF Data URL，支持点击选择或拖入 PDF，上限为 8 MiB。
        </p>
      </div>
      <StatusBadge tone="ok">仅在当前浏览器处理</StatusBadge>
    </header>

    <div
      class="flex flex-wrap items-center gap-3 rounded-lg border border-dashed border-border/90 bg-muted/40 p-3.5"
    >
      <input
        id="base64-file"
        ref="fileInput"
        type="file"
        accept="application/pdf,.pdf"
        aria-label="选择 PDF 文件"
        class="sr-only"
        @change="fileChanged"
      />
      <Button
        type="button"
        variant="outline"
        size="sm"
        :disabled="reading"
        @click="triggerFilePick"
      >
        <Upload class="size-3.5" />
        选择 PDF 文件
      </Button>
      <span
        v-if="selectedFile"
        class="min-w-0 max-w-full truncate text-sm font-medium text-foreground"
        :title="selectedFile.name"
      >
        {{ selectedFile.name }}
        <span class="font-normal text-muted-foreground">
          （{{ formatBytes(selectedFile.size) }} 字节）
        </span>
      </span>
      <span v-else class="text-sm text-muted-foreground">未选择文件，可点击选择或拖入 PDF</span>
      <label
        class="inline-flex cursor-pointer items-center gap-2 text-sm text-foreground select-none"
      >
        <input
          v-model="dataUrl"
          type="checkbox"
          :disabled="reading"
          class="size-4 rounded border-input accent-primary transition-colors"
        />
        输出 PDF Data URL
      </label>
      <Button
        type="button"
        variant="default"
        :disabled="!selectedFile || reading"
        @click="encodeFile"
      >
        <FileCode2 class="size-4" />
        编码为 Base64
      </Button>
    </div>

    <div class="grid gap-2">
      <label for="base64-text" class="text-sm font-medium text-foreground">Base64 文本</label>
      <textarea
        id="base64-text"
        ref="textInput"
        rows="8"
        spellcheck="false"
        autocomplete="off"
        autocapitalize="off"
        wrap="off"
        class="w-full min-w-0 resize-y rounded-lg border border-input bg-muted/35 p-3 font-mono text-xs text-foreground shadow-2xs transition-[border-color,box-shadow,background-color] duration-150 focus:bg-card focus:outline-none focus:ring-2 focus:ring-ring/60"
        @input="textChanged"
        @paste="checkPaste"
      ></textarea>
    </div>

    <div class="flex flex-wrap items-center gap-2.5">
      <Button type="button" variant="default" :disabled="reading" @click="decodeText">
        <FileDown class="size-4" />
        解码为 PDF
      </Button>
      <Button type="button" variant="outline" :disabled="!hasText" @click="copyText">
        <Check v-if="copied" class="size-4 text-emerald-600" />
        <Copy v-else class="size-4" />
        {{ copied ? "已复制" : "复制文本" }}
      </Button>
      <Transition name="fade-soft">
        <a
          v-if="downloadUrl"
          :href="downloadUrl"
          download="decoded.pdf"
          :class="buttonVariants({ variant: 'secondary' })"
        >
          <Download class="size-4" />
          保存 PDF
        </a>
      </Transition>
      <Button type="button" variant="ghost" @click="clear">
        <Trash2 class="size-4" />
        清空
      </Button>
    </div>

    <Transition name="fade-soft">
      <p
        v-if="reading"
        class="rounded-lg border border-border bg-muted/50 px-3.5 py-2 text-sm text-muted-foreground"
        role="status"
      >
        正在读取 PDF 文件…
      </p>
    </Transition>
  </section>
</template>
