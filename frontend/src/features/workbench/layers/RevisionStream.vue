<script setup lang="ts">
import type { editor } from "monaco-editor";
import { computed, reactive, ref, watch } from "vue";
import CodePreview from "@/components/ui/CodePreview.vue";
import { Button } from "@/components/ui/button";
import { Switch } from "@/components/ui/switch";
import type { PdfRevisionLayer } from "../api";
import { formatRevisionStream } from "./revisionStreamFormatter";

const props = defineProps<{
  bytes: Uint8Array;
  revisions: readonly PdfRevisionLayer[];
  selectedLayer: PdfRevisionLayer;
}>();

// Limit the editor model size while keeping the entire byte range available.
const BYTES_PER_SEGMENT = 256 * 1024;

const modes = reactive({
  annotated: false,
  formatted: false,
  inline: false,
  incrementalOnly: false,
});
const switches = [
  { key: "annotated", label: "注释" },
  { key: "formatted", label: "格式化" },
  { key: "inline", label: "内联显示" },
  { key: "incrementalOnly", label: "只看增量" },
] as const;

function updateMode(mode: keyof typeof modes, value: boolean) {
  modes[mode] = value;
  if (mode === "inline" && !value) modes.incrementalOnly = false;
  if (mode === "incrementalOnly" && value) modes.inline = true;
}

const segment = ref(0);
const firstIncrement = computed(() => props.revisions[1]);
const scopeStart = computed(() => {
  if (!modes.inline) return props.selectedLayer.byteStart;
  return modes.incrementalOnly ? (firstIncrement.value?.byteStart ?? 0) : 0;
});
const scopeEnd = computed(() => {
  if (!modes.inline) return props.selectedLayer.byteEnd;
  return modes.incrementalOnly
    ? (props.revisions.at(-1)?.byteEnd ?? props.bytes.length)
    : props.bytes.length;
});
const segmentCount = computed(() =>
  Math.ceil((scopeEnd.value - scopeStart.value) / BYTES_PER_SEGMENT),
);
const segmentStart = computed(() => scopeStart.value + segment.value * BYTES_PER_SEGMENT);
const segmentEnd = computed(() => Math.min(segmentStart.value + BYTES_PER_SEGMENT, scopeEnd.value));
const title = computed(() => {
  if (!modes.inline) return `第 ${props.selectedLayer.revision} 层完整文件流`;
  return modes.incrementalOnly ? "增量修订文件流（内联）" : "整份 PDF 原始文件流（内联）";
});

watch([scopeStart, scopeEnd, () => props.selectedLayer.revision], () => {
  const offsetFromStart = Math.max(0, props.selectedLayer.byteStart - scopeStart.value);
  segment.value = Math.floor(offsetFromStart / BYTES_PER_SEGMENT);
});

const display = computed(() => {
  const start = segmentStart.value;
  const end = segmentEnd.value;
  const formatOptions = {
    annotated: modes.annotated,
    formatted: modes.formatted,
  };
  const decorations: editor.IModelDeltaDecoration[] = [];
  let revealLine: number | undefined;
  if (!modes.inline) {
    return {
      text: formatRevisionStream(props.bytes, start, end, formatOptions),
      decorations,
      revealLine,
    };
  }

  const sections: string[] = [];
  let nextLine = 1;
  let cursor = start;

  function appendSection(stop: number, layer?: PdfRevisionLayer) {
    if (stop <= cursor) return;
    const selected = layer?.revision === props.selectedLayer.revision;
    const label = layer ? `第 ${layer.revision} 层 · ${layer.label}` : "未识别修订层";
    const body = formatRevisionStream(props.bytes, cursor, stop, formatOptions).replace(/\n$/, "");
    const section = modes.annotated ? `── ${label} ──\n${body}` : body;
    const sectionLines = section.split("\n");
    const lineCount = sectionLines.length;
    const lastLineLength = sectionLines[lineCount - 1]?.length ?? 0;
    const className = selected
      ? "zpdf-revision-stream-selected"
      : layer && layer.revision % 2 === 0
        ? "zpdf-revision-stream-even"
        : "zpdf-revision-stream-odd";
    sections.push(section);
    decorations.push({
      range: {
        startLineNumber: nextLine,
        endLineNumber: nextLine + lineCount - 1,
        startColumn: 1,
        endColumn: lastLineLength + 1,
      },
      options: { isWholeLine: true, className },
    });
    if (selected && cursor === layer?.byteStart) revealLine = nextLine;
    nextLine += lineCount;
    cursor = stop;
  }

  for (const layer of props.revisions) {
    if (layer.byteEnd <= cursor) continue;
    if (layer.byteStart >= end) break;
    appendSection(layer.byteStart);
    appendSection(Math.min(end, layer.byteEnd), layer);
  }
  appendSection(end);
  return { text: sections.join("\n"), decorations, revealLine };
});
</script>

<template>
  <section
    class="flex min-h-52 min-w-0 flex-1 flex-col gap-1.5 border-t border-foreground/[0.07] pt-2"
    aria-label="修订层文件流"
  >
    <div class="flex shrink-0 flex-wrap items-center justify-between gap-1.5">
      <h4 class="text-[11px] font-medium text-foreground">{{ title }}</h4>
      <span class="text-[10px] text-muted-foreground">二进制字节以 \xNN 转义显示</span>
    </div>
    <CodePreview
      :text="display.text"
      :title="title"
      language="plaintext"
      :decorations="display.decorations"
      :reveal-line="display.revealLine"
    >
      <label
        v-for="{ key, label } in switches"
        :key="key"
        class="inline-flex items-center gap-1.5 select-none text-[11px] text-muted-foreground has-[:enabled]:cursor-pointer has-[:enabled]:hover:text-foreground"
        :title="
          key === 'incrementalOnly' && !firstIncrement ? '当前 PDF 没有增量修订层' : undefined
        "
      >
        <Switch
          :model-value="modes[key]"
          :disabled="key === 'incrementalOnly' && !firstIncrement"
          :aria-label="label"
          @update:model-value="updateMode(key, $event)"
        />
        <span :class="modes[key] ? 'font-medium text-foreground' : ''">{{ label }}</span>
      </label>
      <div
        v-if="segmentCount > 1"
        class="inline-flex items-center gap-1"
        role="group"
        aria-label="原始文件流分段"
      >
        <Button
          type="button"
          variant="ghost"
          size="xs"
          :disabled="segment === 0"
          @click="segment--"
        >
          上一段
        </Button>
        <span class="text-[10px] tabular-nums text-muted-foreground" aria-live="polite">
          {{ segment + 1 }} / {{ segmentCount }}
        </span>
        <Button
          type="button"
          variant="ghost"
          size="xs"
          :disabled="segment + 1 >= segmentCount"
          @click="segment++"
        >
          下一段
        </Button>
      </div>
    </CodePreview>
  </section>
</template>

<style>
.monaco-editor .view-overlays {
  isolation: isolate;
}

.monaco-editor .zpdf-revision-stream-odd,
.monaco-editor .zpdf-revision-stream-even,
.monaco-editor .zpdf-revision-stream-selected {
  z-index: -1;
}

.monaco-editor .zpdf-revision-stream-odd {
  background: #dfe8f3;
}

.monaco-editor .zpdf-revision-stream-even {
  background: #e5e5ea;
}

.monaco-editor .zpdf-revision-stream-selected {
  background: #b6d4f7;
}

.dark .monaco-editor .zpdf-revision-stream-odd {
  background: #1f2b38;
}

.dark .monaco-editor .zpdf-revision-stream-even {
  background: #2c2c32;
}

.dark .monaco-editor .zpdf-revision-stream-selected {
  background: #1a3f6b;
}
</style>
