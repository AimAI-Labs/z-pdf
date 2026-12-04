<script setup lang="ts">
import { onMounted, onUnmounted, ref } from "vue";
import StatusBadge from "../../components/ui/StatusBadge.vue";
import { decodePdf, encodePdf, maxInputLength, maxPdfBytes } from "./pdfBase64";

const fileInput = ref<HTMLInputElement | null>(null);
const textInput = ref<HTMLTextAreaElement | null>(null);
const hasFile = ref(false);
const hasText = ref(false);
const dataUrl = ref(false);
const reading = ref(false);
const downloadUrl = ref("");
const status = ref("");
const error = ref("");
let reader: FileReader | null = null;
let revision = 0;

function resetResult() {
  revision++;
  reader?.abort();
  reader = null;
  reading.value = false;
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
  <section class="tool-card" aria-labelledby="base64-title">
    <header class="tool-header">
      <h1 id="base64-title">本地 PDF ⇄ Base64 工具</h1>
      <StatusBadge tone="ok">仅在当前浏览器处理</StatusBadge>
    </header>
    <p class="description">支持纯 Base64 和 PDF Data URL，PDF 上限为 8 MiB。</p>

    <div class="file-controls">
      <label for="base64-file">选择 PDF 文件</label>
      <input
        id="base64-file"
        ref="fileInput"
        type="file"
        accept="application/pdf,.pdf"
        @change="fileChanged"
      />
      <label class="format-control">
        <input v-model="dataUrl" type="checkbox" :disabled="reading" />
        输出 PDF Data URL
      </label>
      <button type="button" :disabled="!hasFile || reading" @click="encodeFile">
        编码为 Base64
      </button>
    </div>

    <label for="base64-text">Base64 文本</label>
    <textarea
      id="base64-text"
      ref="textInput"
      rows="8"
      spellcheck="false"
      autocomplete="off"
      autocapitalize="off"
      wrap="off"
      @input="textChanged"
      @paste="checkPaste"
    ></textarea>

    <div class="text-controls">
      <button type="button" :disabled="reading" @click="decodeText">解码为 PDF</button>
      <button type="button" :disabled="!hasText" @click="copyText">复制文本</button>
      <a v-if="downloadUrl" :href="downloadUrl" download="decoded.pdf">保存 PDF</a>
      <button type="button" @click="clear">清空</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="reading || status" class="description" role="status">
      {{ reading ? "正在读取 PDF 文件…" : status }}
    </p>
  </section>
</template>

<style scoped>
.tool-card {
  display: grid;
  gap: 0.75rem;
  padding: 1.25rem;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--surface);
}

.tool-header,
.file-controls,
.text-controls,
.format-control {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0.75rem;
}

.tool-header {
  justify-content: space-between;
}

.tool-header h1 {
  margin: 0;
  font-size: 1.2rem;
}

.description,
.error {
  margin: 0;
}

.description {
  color: var(--text-secondary);
}

.error {
  color: #991b1b;
}

input[type="file"] {
  max-inline-size: 100%;
}

textarea {
  inline-size: 100%;
  min-inline-size: 0;
  padding: 0.65rem;
  resize: vertical;
  border: 1px solid var(--border);
  border-radius: 6px;
  color: var(--text-primary);
  background: var(--surface-subtle);
}

button,
.text-controls a {
  padding: 0.4rem 0.75rem;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: var(--surface);
  color: var(--accent);
  font: inherit;
}

button:disabled {
  color: var(--text-secondary);
}
</style>
