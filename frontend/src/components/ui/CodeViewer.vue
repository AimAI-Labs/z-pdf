<script setup lang="ts">
import { Search } from "@lucide/vue";
import type { editor } from "monaco-editor";
import { onMounted, onUnmounted, ref, useTemplateRef, watch } from "vue";
import { Button } from "@/components/ui/button";
import { resolvedTheme } from "@/lib/theme";

const props = defineProps<{
  text: string;
  language: "xml" | "plaintext";
  title: string;
  lineNumbers?: readonly number[];
}>();

const host = useTemplateRef<HTMLDivElement>("host");
const ready = ref(false);
const failed = ref(false);
let editorApi: typeof editor | undefined;
let instance: editor.IStandaloneCodeEditor | undefined;
let model: editor.ITextModel | undefined;
let disposed = false;

function updateModel() {
  if (!instance || !editorApi) return;
  const previous = model;
  model = editorApi.createModel(props.text, props.language);
  instance.setModel(model);
  previous?.dispose();
  instance.setPosition({ lineNumber: 1, column: 1 });
  instance.setScrollPosition({ scrollTop: 0, scrollLeft: 0 });
}

function applyEditorTheme() {
  editorApi?.setTheme(resolvedTheme.value === "dark" ? "vs-dark" : "vs");
}

function updateLineNumbers() {
  const original = props.lineNumbers;
  instance?.updateOptions({
    lineNumbers: original ? (line) => String(original[line - 1] ?? line) : "on",
  });
}

onMounted(async () => {
  try {
    const { editor: api } = await import("./monaco");
    if (disposed || !host.value) return;
    editorApi = api;
    instance = api.create(host.value, {
      model: null,
      readOnly: true,
      domReadOnly: true,
      tabFocusMode: true,
      ariaLabel: props.title,
      automaticLayout: true,
      // Simple wrapping keeps large minified XML lines readable without DOM measurement.
      wordWrap: "on",
      wrappingStrategy: "simple",
      maxTokenizationLineLength: 4000,
      largeFileOptimizations: true,
      bracketPairColorization: { enabled: false },
      occurrencesHighlight: "off",
      selectionHighlight: false,
      folding: false,
      minimap: { enabled: false },
      renderLineHighlight: "none",
      scrollBeyondLastLine: false,
      links: false,
      fontSize: 12,
    });
    applyEditorTheme();
    updateModel();
    updateLineNumbers();
    ready.value = true;
  } catch {
    failed.value = true;
  }
});

watch(() => [props.text, props.language] as const, updateModel);
watch(() => props.lineNumbers, updateLineNumbers);
watch(resolvedTheme, applyEditorTheme);
watch(
  () => props.title,
  (ariaLabel) => instance?.updateOptions({ ariaLabel }),
);

onUnmounted(() => {
  disposed = true;
  instance?.dispose();
  model?.dispose();
});

function find() {
  instance?.focus();
  void instance?.getAction("actions.find")?.run();
}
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
