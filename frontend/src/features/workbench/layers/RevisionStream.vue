<script setup lang="ts">
import type { editor } from "monaco-editor";
import { SwitchRoot, SwitchThumb } from "reka-ui";
import { computed, ref, watch } from "vue";
import CodePreview from "@/components/ui/CodePreview.vue";
import { Button } from "@/components/ui/button";
import type { PdfRevisionLayer } from "../api";

const props = defineProps<{
  bytes: Uint8Array;
  revisions: readonly PdfRevisionLayer[];
  selectedLayer: PdfRevisionLayer;
}>();

// Limit the editor model size while keeping the entire byte range available.
const BYTES_PER_SEGMENT = 256 * 1024;
const BYTE_TEXT = Array.from({ length: 256 }, (_, byte) => {
  if (byte === 0x5c) return "\\\\";
  if (byte === 9 || byte === 10 || (byte >= 32 && byte <= 126)) return String.fromCharCode(byte);
  return `\\x${byte.toString(16).padStart(2, "0").toUpperCase()}`;
});

const inline = ref(false);
const segment = ref(0);
const scopeStart = computed(() => (inline.value ? 0 : props.selectedLayer.byteStart));
const scopeEnd = computed(() => (inline.value ? props.bytes.length : props.selectedLayer.byteEnd));
const segmentCount = computed(() =>
  Math.ceil((scopeEnd.value - scopeStart.value) / BYTES_PER_SEGMENT),
);
const segmentStart = computed(() => scopeStart.value + segment.value * BYTES_PER_SEGMENT);
const segmentEnd = computed(() => Math.min(segmentStart.value + BYTES_PER_SEGMENT, scopeEnd.value));
const title = computed(() =>
  inline.value ? "整份 PDF 原始文件流（内联）" : `第 ${props.selectedLayer.revision} 层完整文件流`,
);

watch([inline, () => props.selectedLayer.revision], () => {
  segment.value = inline.value ? Math.floor(props.selectedLayer.byteStart / BYTES_PER_SEGMENT) : 0;
});

function displayBytes(start: number, end: number) {
  let text = "";
  for (const byte of props.bytes.subarray(start, end)) text += BYTE_TEXT[byte];
  return text;
}

const display = computed(() => {
  const start = segmentStart.value;
  const end = segmentEnd.value;
  const decorations: editor.IModelDeltaDecoration[] = [];
  let revealLine: number | undefined;
  if (!inline.value) return { text: displayBytes(start, end), decorations, revealLine };

  const sections: string[] = [];
  let nextLine = 1;
  let cursor = start;

  function appendSection(stop: number, layer?: PdfRevisionLayer) {
    if (stop <= cursor) return;
    const selected = layer?.revision === props.selectedLayer.revision;
    const label = layer ? `第 ${layer.revision} 层 · ${layer.label}` : "未识别修订层";
    const section = `── ${label} ──\n${displayBytes(cursor, stop)}`;
    const lineCount = section.split("\n").length;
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
        endColumn: section.length - section.lastIndexOf("\n"),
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
        class="inline-flex cursor-pointer items-center gap-1.5 text-[11px] text-muted-foreground hover:text-foreground"
      >
        <SwitchRoot
          v-model="inline"
          aria-label="内联显示整份 PDF 文件流"
          class="relative inline-flex h-4 w-7 shrink-0 items-center rounded-full border border-foreground/15 bg-muted focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring data-[state=checked]:border-primary data-[state=checked]:bg-primary"
        >
          <SwitchThumb
            class="block size-3 translate-x-0.5 rounded-full bg-background shadow-xs data-[state=checked]:translate-x-3.5"
          />
        </SwitchRoot>
        内联显示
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
.monaco-editor .zpdf-revision-stream-odd {
  background: color-mix(in srgb, var(--primary) 7%, transparent);
}

.monaco-editor .zpdf-revision-stream-even {
  background: color-mix(in srgb, var(--foreground) 8%, transparent);
}

.monaco-editor .zpdf-revision-stream-selected {
  background: color-mix(in srgb, var(--primary) 20%, transparent);
  box-shadow: inset 2px 0 var(--primary);
}
</style>
