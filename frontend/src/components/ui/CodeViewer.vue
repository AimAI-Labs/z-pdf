<script setup lang="ts">
import { Search } from "@lucide/vue";
import type { editor } from "monaco-editor";
import { onMounted, useTemplateRef, watch } from "vue";
import { Button } from "@/components/ui/button";
import { type MonacoLanguage, useMonacoEditor } from "./useMonacoEditor";

const props = defineProps<{
  text: string;
  language: MonacoLanguage;
  title: string;
  lineNumbers?: readonly number[];
  decorations?: readonly editor.IModelDeltaDecoration[];
  revealLine?: number;
  revealToken?: number;
}>();

const emit = defineEmits<{
  "mouse-down": [event: editor.IEditorMouseEvent];
}>();

const host = useTemplateRef<HTMLDivElement>("host");

function lineNumberOption(original?: readonly number[]) {
  return original ? (line: number) => String(original[line - 1] ?? line) : ("on" as const);
}

const { ready, failed, mount, setModel, updateOptions, setDecorations, find } = useMonacoEditor({
  buildOptions: () => ({
    readOnly: true,
    domReadOnly: true,
    ariaLabel: props.title,
    maxTokenizationLineLength: 4000,
    renderLineHighlight: "none",
    lineNumbers: lineNumberOption(props.lineNumbers),
  }),
  onMouseDown: (event) => emit("mouse-down", event),
});

onMounted(() => {
  if (!host.value) return;
  void mount(host.value, { text: () => props.text, language: props.language, resetScroll: true });
});

watch(
  () => [props.text, props.language] as const,
  ([text, language]) => setModel(text, language, true),
);
watch(
  () => props.lineNumbers,
  (original) => updateOptions({ lineNumbers: lineNumberOption(original) }),
);
watch(
  () => props.title,
  (ariaLabel) => updateOptions({ ariaLabel }),
);
watch(
  [
    ready,
    () => props.decorations,
    () => props.revealLine,
    () => props.revealToken,
    () => props.text,
    () => props.language,
  ],
  ([isReady, decorations, revealLine]) => {
    if (isReady) setDecorations(decorations ?? [], revealLine);
  },
  { flush: "post" },
);
</script>

<template>
  <div
    class="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden rounded-md border border-input bg-background"
  >
    <div
      class="flex shrink-0 flex-wrap items-center justify-between gap-1.5 border-b border-border px-2 py-1"
    >
      <div class="flex min-w-0 flex-wrap items-center gap-1.5">
        <slot />
      </div>
      <Button v-if="ready" type="button" variant="ghost" size="xs" @click="find">
        <Search class="size-3.5" />
        查找
      </Button>
    </div>
    <p v-if="!ready" class="px-3 py-2 text-xs text-muted-foreground" role="status">
      {{ failed ? "编辑器加载失败。可使用复制或下载查看原文。" : "正在加载文本编辑器…" }}
    </p>
    <div ref="host" class="min-h-0 w-full flex-1" />
  </div>
</template>
