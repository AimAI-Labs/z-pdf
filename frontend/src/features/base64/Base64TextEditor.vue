<script setup lang="ts">
import { Check, Copy, Search, Trash2 } from "@lucide/vue";
import { onUnmounted, ref, useTemplateRef, watch } from "vue";
import { Button } from "@/components/ui/button";
import { toast } from "@/components/ui/toast";
import { useMonacoEditor } from "@/components/ui/useMonacoEditor";
import { maxInputLength } from "./pdfBase64";

const props = defineProps<{
  open: boolean;
  reading?: boolean;
}>();

const emit = defineEmits<{
  "user-edit": [];
  clear: [];
}>();

const editorHost = useTemplateRef<HTMLDivElement>("editorHost");
const fallbackInput = useTemplateRef<HTMLTextAreaElement>("fallbackInput");

const hasText = ref(false);
const textLength = ref(0);
const copied = ref(false);

let copyTimer: number | undefined;
let copyRevision = 0;
let pendingText: string | null = null;

function resetCopyState() {
  copyRevision++;
  copied.value = false;
  window.clearTimeout(copyTimer);
}

const {
  ready: editorReady,
  failed: editorFailed,
  contentLeft,
  lineHeight,
  mount,
  dispose,
  setValue,
  getValue,
  hasModel,
  selectAll,
  find,
} = useMonacoEditor({
  buildOptions: () => ({
    readOnly: false,
    ariaLabel: "Base64 文本",
    maxTokenizationLineLength: 1000,
    unicodeHighlight: {
      ambiguousCharacters: false,
      invisibleCharacters: false,
    },
    lineNumbers: "on",
  }),
  onUserChange: (length) => {
    resetCopyState();
    emit("user-edit");
    if (length > maxInputLength) {
      setValue("", false);
      textLength.value = 0;
      hasText.value = false;
      toast.error("Base64 文本超过输入上限。");
      return;
    }
    textLength.value = length;
    hasText.value = length > 0;
  },
});

watch(
  [() => props.open, editorHost],
  ([open, host]) => {
    if (open && host) {
      void mount(host, {
        text: () => {
          const initial = pendingText ?? "";
          pendingText = null;
          textLength.value = initial.length;
          hasText.value = initial.length > 0;
          return initial;
        },
        language: "plaintext",
      });
    } else if (!open) {
      dispose();
    }
  },
  { flush: "post" },
);

function getText(): string {
  if (hasModel()) return getValue();
  if (fallbackInput.value) return fallbackInput.value.value;
  return pendingText ?? "";
}

function setText(next: string) {
  pendingText = null;
  if (hasModel()) {
    setValue(next, true);
  } else if (fallbackInput.value) {
    fallbackInput.value.value = next;
  } else {
    pendingText = next;
  }
  textLength.value = next.length;
  hasText.value = next.length > 0;
}

function clear() {
  resetCopyState();
  setText("");
}

function handleClearClick() {
  clear();
  emit("clear");
}

function fallbackTextChanged() {
  resetCopyState();
  emit("user-edit");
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

async function copyText() {
  const text = getText();
  if (!text) return;
  const current = copyRevision;
  try {
    await navigator.clipboard.writeText(text);
    if (current === copyRevision) {
      toast.success("已复制到剪贴板。");
      copied.value = true;
      window.clearTimeout(copyTimer);
      copyTimer = window.setTimeout(() => {
        copied.value = false;
      }, 1800);
    }
  } catch {
    if (current === copyRevision) {
      if (!selectAll() && fallbackInput.value) {
        fallbackInput.value.focus();
        fallbackInput.value.select();
      }
      toast.info("已选中文本，请使用系统复制快捷键。");
    }
  }
}

onUnmounted(() => {
  resetCopyState();
  pendingText = null;
});

defineExpose({ getText, setText, clear, resetCopyState });
</script>

<template>
  <div class="flex min-h-[16rem] flex-1 flex-col gap-1.5">
    <div class="flex shrink-0 flex-wrap items-center justify-between gap-2">
      <div class="flex items-baseline gap-2">
        <span class="text-[13px] font-semibold tracking-[-0.012em] text-foreground">
          Base64 文本
        </span>
        <span v-if="hasText" class="text-[11px] tabular-nums text-muted-foreground">
          {{ textLength.toLocaleString("zh-CN") }} 字符
        </span>
      </div>
      <div class="flex items-center gap-1 max-sm:[&>button]:min-h-10">
        <Button
          v-if="editorReady && !editorFailed"
          type="button"
          variant="ghost"
          size="xs"
          @click="find"
        >
          <Search class="size-3.5" />
          查找
        </Button>
        <Button type="button" variant="ghost" size="xs" :disabled="!hasText" @click="copyText">
          <Check v-if="copied" class="size-3.5 text-emerald-600 dark:text-emerald-400" />
          <Copy v-else class="size-3.5" />
          {{ copied ? "已复制" : "复制" }}
        </Button>
        <Button
          type="button"
          variant="ghost"
          size="xs"
          :disabled="!hasText && !reading"
          @click="handleClearClick"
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
      <p v-if="!editorReady" class="px-3 py-2 text-[12px] text-muted-foreground" role="status">
        正在加载文本编辑器…
      </p>
      <p
        v-else-if="!hasText"
        class="pointer-events-none absolute top-0 right-4 z-10 pr-1 text-[12px] text-muted-foreground/80"
        :style="{
          left: `${contentLeft}px`,
          lineHeight: `${lineHeight || 18}px`,
        }"
      >
        在此粘贴纯 Base64 或 data:application/pdf;base64,… 文本，或点击上方编码当前 PDF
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
</template>
