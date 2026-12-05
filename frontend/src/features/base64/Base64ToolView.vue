<script setup lang="ts">
import { Check, Copy, Download, FileCode2, FileDown, Trash2 } from "@lucide/vue";
import { onMounted, onUnmounted, ref } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button, buttonVariants } from "@/components/ui/button";
import { decodePdf, encodePdf, maxInputLength, maxPdfBytes } from "./pdfBase64";

const fileInput = ref<HTMLInputElement | null>(null);
const textInput = ref<HTMLTextAreaElement | null>(null);
const hasFile = ref(false);
const hasText = ref(false);
const dataUrl = ref(false);
const reading = ref(false);
const copied = ref(false);
const downloadUrl = ref("");
const status = ref("");
const error = ref("");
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
  status.value = "";
  error.value = "";
}

function fileChanged() {
  resetResult();
  hasFile.value = !!fileInput.value?.files?.length;
}

function textChanged() {
  resetResult();
  const input = textInput.value;
  if (input && input.textLength > maxInputLength) {
    input.value = "";
    error.value = "Base64 文本超过输入上限。";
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
    status.value = "";
    error.value = "粘贴后的 Base64 文本将超过输入上限。";
  }
}

function encodeFile() {
  resetResult();
  const file = fileInput.value?.files?.[0];
  if (!file?.size) {
    error.value = "请选择非空的 PDF 文件。";
    return;
  }
  if (file.size > maxPdfBytes) {
    error.value = "PDF 文件超过 8 MiB。";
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
      error.value = "无法读取 PDF 文件。";
      return;
    }
    try {
      textInput.value.value = encodePdf(new Uint8Array(current.result), outputDataUrl);
      hasText.value = true;
      status.value = `已编码 ${formatBytes(file.size)} 字节。`;
    } catch (issue) {
      error.value = message(issue, "无法编码 PDF 文件。");
    }
  };
  current.onerror = () => {
    if (reader === current) {
      reader = null;
      reading.value = false;
      error.value = "无法读取 PDF 文件。";
    }
  };
  try {
    current.readAsArrayBuffer(file);
  } catch {
    reader = null;
    reading.value = false;
    error.value = "无法读取 PDF 文件。";
  }
}

function decodeText() {
  resetResult();
  try {
    const bytes = decodePdf(textInput.value?.value ?? "");
    downloadUrl.value = URL.createObjectURL(new Blob([bytes], { type: "application/pdf" }));
    status.value = `已解码 ${formatBytes(bytes.length)} 字节，可保存 PDF。`;
  } catch (issue) {
    error.value = message(issue, "无法解码 Base64 文本。");
  }
}

async function copyText() {
  const input = textInput.value;
  if (!input?.textLength) {
    return;
  }
  const current = revision;
  error.value = "";
  try {
    await navigator.clipboard.writeText(input.value);
    if (current === revision) {
      status.value = "已复制到剪贴板。";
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
      status.value = "已选中文本，请使用系统复制快捷键。";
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
  hasFile.value = false;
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
    class="grid gap-4 rounded-xl border border-border bg-card p-6 shadow-xs"
    aria-labelledby="base64-title"
  >
    <header class="flex flex-wrap items-center justify-between gap-3">
      <div class="space-y-1">
        <h1 id="base64-title" class="text-lg font-semibold tracking-tight text-foreground">
          本地 PDF ⇄ Base64 工具
        </h1>
        <p class="text-sm text-muted-foreground">
          支持纯 Base64 和 PDF Data URL，PDF 上限为 8 MiB。
        </p>
      </div>
      <StatusBadge tone="ok">仅在当前浏览器处理</StatusBadge>
    </header>

    <div
      class="flex flex-wrap items-center gap-3 rounded-lg border border-border/80 bg-muted/40 p-3.5"
    >
      <label for="base64-file" class="text-sm font-medium text-foreground">选择 PDF 文件</label>
      <input
        id="base64-file"
        ref="fileInput"
        type="file"
        accept="application/pdf,.pdf"
        class="max-w-full text-sm text-muted-foreground file:mr-3 file:rounded-md file:border file:border-input file:bg-card file:px-2.5 file:py-1 file:text-xs file:font-medium file:text-foreground file:transition-colors file:duration-150 hover:file:bg-accent"
        @change="fileChanged"
      />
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
      <Button type="button" variant="default" :disabled="!hasFile || reading" @click="encodeFile">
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
        v-if="error"
        class="rounded-lg border border-red-200 bg-red-50 px-3.5 py-2 text-sm text-destructive"
        role="alert"
      >
        {{ error }}
      </p>
    </Transition>
    <Transition name="fade-soft">
      <p
        v-if="reading || status"
        class="rounded-lg border border-border bg-muted/50 px-3.5 py-2 text-sm text-muted-foreground"
        role="status"
      >
        {{ reading ? "正在读取 PDF 文件…" : status }}
      </p>
    </Transition>
  </section>
</template>
