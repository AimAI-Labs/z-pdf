<script setup lang="ts">
import {
  Check,
  Copy,
  Download,
  FileCode2,
  FileDown,
  FileSearch,
  Search,
  Trash2,
  Upload,
  X,
} from "@lucide/vue";
import type { editor } from "monaco-editor";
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
import { computed, onMounted, onUnmounted, ref, useTemplateRef, watch } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { toast } from "@/components/ui/toast";
import { useFileDrop } from "@/lib/fileDrop";
import { resolvedTheme } from "@/lib/theme";
import { decodePdf, encodePdf, maxInputLength, maxPdfBytes } from "./pdfBase64";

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
const editorHost = useTemplateRef<HTMLDivElement>("editorHost");
const fallbackInput = useTemplateRef<HTMLTextAreaElement>("fallbackInput");

const hasText = ref(false);
const textLength = ref(0);
const dataUrl = ref(false);
const reading = ref(false);
const copied = ref(false);
const editorReady = ref(false);
const editorFailed = ref(false);

let reader: FileReader | null = null;
let copyTimer: number | undefined;
let revision = 0;

let editorApi: typeof editor | undefined;
let instance: editor.IStandaloneCodeEditor | undefined;
let model: editor.ITextModel | undefined;
let contentListener: { dispose: () => void } | undefined;
let editorGeneration = 0;
let applyingProgrammaticEdit = false;
let pendingText: string | null = null;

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

function resetTransient() {
  revision++;
  reader?.abort();
  reader = null;
  reading.value = false;
  copied.value = false;
  window.clearTimeout(copyTimer);
}

function getEditorText(): string {
  if (model) return model.getValue();
  if (fallbackInput.value) return fallbackInput.value.value;
  return pendingText ?? "";
}

function setEditorText(next: string) {
  pendingText = null;
  if (model) {
    applyingProgrammaticEdit = true;
    try {
      model.setValue(next);
    } finally {
      applyingProgrammaticEdit = false;
    }
    instance?.setPosition({ lineNumber: 1, column: 1 });
    instance?.setScrollPosition({ scrollTop: 0, scrollLeft: 0 });
  } else if (fallbackInput.value) {
    fallbackInput.value.value = next;
  } else {
    pendingText = next;
  }
  textLength.value = next.length;
  hasText.value = next.length > 0;
}

function applyEditorTheme() {
  editorApi?.setTheme(resolvedTheme.value === "dark" ? "vs-dark" : "vs");
}

function disposeEditor() {
  editorGeneration++;
  contentListener?.dispose();
  contentListener = undefined;
  instance?.dispose();
  instance = undefined;
  model?.dispose();
  model = undefined;
  editorReady.value = false;
}

async function initEditor(host: HTMLDivElement) {
  if (instance || editorFailed.value) return;
  const currentGen = ++editorGeneration;
  try {
    const { editor: api } = await import("@/components/ui/monaco");
    if (currentGen !== editorGeneration || !props.open || editorHost.value !== host) return;

    editorApi = api;
    const initial = pendingText ?? "";
    pendingText = null;
    model = api.createModel(initial, "plaintext");
    instance = api.create(host, {
      model,
      readOnly: false,
      tabFocusMode: true,
      ariaLabel: "Base64 文本",
      automaticLayout: true,
      wordWrap: "on",
      wrappingStrategy: "simple",
      maxTokenizationLineLength: 1000,
      largeFileOptimizations: true,
      bracketPairColorization: { enabled: false },
      occurrencesHighlight: "off",
      selectionHighlight: false,
      folding: false,
      minimap: { enabled: false },
      unicodeHighlight: {
        ambiguousCharacters: false,
        invisibleCharacters: false,
      },
      scrollBeyondLastLine: false,
      lineNumbers: "on",
      links: false,
      fontSize: 12,
    });
    applyEditorTheme();

    contentListener = model.onDidChangeContent(() => {
      if (applyingProgrammaticEdit || !model) return;
      resetTransient();
      const length = model.getValueLength();
      if (length > maxInputLength) {
        applyingProgrammaticEdit = true;
        try {
          model.setValue("");
        } finally {
          applyingProgrammaticEdit = false;
        }
        textLength.value = 0;
        hasText.value = false;
        toast.error("Base64 文本超过输入上限。");
        return;
      }
      textLength.value = length;
      hasText.value = length > 0;
    });

    textLength.value = initial.length;
    hasText.value = initial.length > 0;
    editorReady.value = true;
  } catch {
    if (currentGen === editorGeneration) {
      editorFailed.value = true;
    }
  }
}

watch(
  [() => props.open, editorHost],
  ([open, host]) => {
    if (open && host) {
      void initEditor(host);
    } else if (!open) {
      disposeEditor();
    }
  },
  { flush: "post" },
);

watch(resolvedTheme, applyEditorTheme);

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
    if (!(current.result instanceof ArrayBuffer)) {
      toast.error("无法读取 PDF 文件。");
      return;
    }
    try {
      const bytes = new Uint8Array(current.result);
      setEditorText(encodePdf(bytes, outputDataUrl));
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

  resetTransient();
  try {
    setEditorText(encodePdf(bytes, dataUrl.value));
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
    bytes = decodePdf(getEditorText());
  } catch (issue) {
    toast.error(message(issue, "无法解码 Base64 文本。"));
    return;
  }

  guardReplace("放弃未应用的修改？", "解码 Base64 预览新 PDF 后，当前字段草稿将被清空。", () => {
    emit("loaded-local", { bytes, filename: "decoded.pdf" });
    toast.success(`已解码 ${formatBytes(bytes.byteLength)} 字节，已在左侧预览。`);
  });
}

function fallbackTextChanged() {
  resetTransient();
  const input = fallbackInput.value;
  if (input && input.textLength > maxInputLength) {
    input.value = "";
    toast.error("Base64 文本超过输入上限。");
  }
  const len = input?.textLength ?? 0;
  textLength.value = len;
  hasText.value = len > 0;
}

function checkFallbackPaste(event: ClipboardEvent) {
  const input = fallbackInput.value;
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

function findInEditor() {
  instance?.focus();
  void instance?.getAction("actions.find")?.run();
}

async function copyText() {
  const text = getEditorText();
  if (!text) return;
  const current = revision;
  try {
    await navigator.clipboard.writeText(text);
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
      if (instance && model) {
        instance.focus();
        instance.setSelection(model.getFullModelRange());
      } else if (fallbackInput.value) {
        fallbackInput.value.focus();
        fallbackInput.value.select();
      }
      toast.info("已选中文本，请使用系统复制快捷键。");
    }
  }
}

function clearText() {
  resetTransient();
  if (fileInput.value) {
    fileInput.value.value = "";
  }
  setEditorText("");
}

function handleInteractOutside(event: Event) {
  const target = event.target as Element | null;
  if (target?.closest('[role="alertdialog"]')) {
    event.preventDefault();
  }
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
  disposeEditor();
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
        <SplitterGroup direction="horizontal" class="h-full">
          <SplitterPanel :default-size="58" :min-size="10" :max-size="68" class="max-md:hidden" />
          <SplitterResizeHandle
            aria-label="调整 Base64 抽屉宽度"
            class="group/handle pointer-events-auto relative z-10 -mr-1 w-2 touch-none cursor-col-resize bg-transparent outline-none max-md:hidden"
          >
            <span
              aria-hidden="true"
              class="pointer-events-none absolute inset-y-0 left-1/2 w-px -translate-x-1/2 bg-border transition-colors duration-150 group-hover/handle:bg-foreground/30 group-data-[state=drag]/handle:bg-foreground/45"
            />
          </SplitterResizeHandle>
          <SplitterPanel
            :default-size="42"
            :min-size="32"
            :max-size="90"
            class="max-md:flex-[1_1_0%]!"
          >
            <aside
              class="pointer-events-auto relative flex h-full min-h-0 min-w-0 flex-col bg-card shadow-2xl motion-safe:group-data-[state=open]/drawer:animate-in motion-safe:group-data-[state=closed]/drawer:animate-out motion-safe:slide-in-from-right-full motion-safe:slide-out-to-right-full motion-safe:duration-200"
              aria-labelledby="base64-drawer-title"
              v-on="dropHandlers"
            >
              <div
                v-if="dragging"
                class="apple-frosted pointer-events-none absolute inset-0 z-30 flex flex-col items-center justify-center p-6"
                aria-hidden="true"
              >
                <div
                  class="flex flex-col items-center gap-3 rounded-lg border-2 border-dashed border-primary bg-card/95 px-8 py-7 text-center"
                >
                  <div class="flex size-11 items-center justify-center rounded-full bg-primary/10">
                    <Upload class="size-5 text-primary" />
                  </div>
                  <p class="text-[15px] font-semibold tracking-[-0.016em] text-foreground">
                    松开鼠标以本地预览并编码为 Base64
                  </p>
                  <p class="text-[12px] text-muted-foreground">
                    仅在浏览器本地处理（不上传服务端），单个 PDF 上限 8 MiB
                  </p>
                </div>
              </div>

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
                    class="size-7 shrink-0"
                    aria-label="关闭 Base64 抽屉"
                  >
                    <X class="size-4" />
                  </Button>
                </DialogClose>
              </header>

              <div class="drawer-body flex min-h-0 flex-1 flex-col gap-3.5 overflow-y-auto p-4">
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

                <div class="flex min-h-[16rem] flex-1 flex-col gap-1.5">
                  <div class="flex shrink-0 items-center justify-between gap-2">
                    <div class="flex items-baseline gap-2">
                      <span class="text-[13px] font-semibold tracking-[-0.012em] text-foreground">
                        Base64 文本
                      </span>
                      <span v-if="hasText" class="text-[11px] tabular-nums text-muted-foreground">
                        {{ textLength.toLocaleString("zh-CN") }} 字符
                      </span>
                    </div>
                    <div class="flex items-center gap-1">
                      <Button
                        v-if="editorReady && !editorFailed"
                        type="button"
                        variant="ghost"
                        size="xs"
                        @click="findInEditor"
                      >
                        <Search class="size-3.5" />
                        查找
                      </Button>
                      <Button
                        type="button"
                        variant="ghost"
                        size="xs"
                        :disabled="!hasText"
                        @click="copyText"
                      >
                        <Check
                          v-if="copied"
                          class="size-3.5 text-emerald-600 dark:text-emerald-400"
                        />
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

                  <div
                    v-if="!editorFailed"
                    class="relative flex min-h-0 flex-1 flex-col overflow-hidden rounded-md border border-input bg-background"
                  >
                    <p
                      v-if="!editorReady"
                      class="px-3 py-2 text-[12px] text-muted-foreground"
                      role="status"
                    >
                      正在加载文本编辑器…
                    </p>
                    <p
                      v-else-if="!hasText"
                      class="pointer-events-none absolute top-2 left-14 right-4 z-10 text-[12px] text-muted-foreground/80"
                    >
                      在此粘贴纯 Base64 或 data:application/pdf;base64,… 文本，或点击上方编码当前
                      PDF
                    </p>
                    <div ref="editorHost" class="min-h-0 w-full flex-1" />
                  </div>

                  <textarea
                    v-else
                    id="base64-text"
                    ref="fallbackInput"
                    rows="10"
                    spellcheck="false"
                    autocomplete="off"
                    autocapitalize="off"
                    wrap="off"
                    aria-label="Base64 文本"
                    placeholder="在此粘贴纯 Base64 或 data:application/pdf;base64,… 文本，或点击上方编码当前 PDF"
                    class="min-h-0 w-full min-w-0 flex-1 resize-y rounded-md border border-input bg-background p-3 font-mono text-[12px] leading-relaxed text-foreground transition-[border-color,background-color] duration-150 focus:border-ring focus:bg-card focus:outline-2 focus:outline-offset-0 focus:outline-ring"
                    @input="fallbackTextChanged"
                    @paste="checkFallbackPaste"
                  ></textarea>
                </div>

                <div class="flex shrink-0 flex-wrap items-center gap-2">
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
