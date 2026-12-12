<script setup lang="ts">
import type { editor } from "monaco-editor";
import { computed, reactive, ref, watch } from "vue";
import CodePreview from "@/components/ui/CodePreview.vue";
import { Button } from "@/components/ui/button";
import { Switch } from "@/components/ui/switch";
import type { PdfRevisionLayer } from "../api";
import { getRevisionColor, revisionSlotClass } from "./revisionColors";
import { formatRevisionStream } from "./revisionStreamFormatter";

const props = defineProps<{
  bytes: Uint8Array;
  revisions: readonly PdfRevisionLayer[];
  selectedLayer: PdfRevisionLayer;
}>();

const emit = defineEmits<{
  "select-layer": [revision: number];
}>();

// Limit the editor model size while keeping the entire byte range available.
const BYTES_PER_SEGMENT = 256 * 1024;
const OVERVIEW_RULER_FULL = 7 as editor.OverviewRulerLane;

const modes = reactive({
  annotated: false,
  formatted: false,
  escapeBinary: true,
  inline: false,
  incrementalOnly: false,
});
const switches = [
  { key: "annotated", label: "注释" },
  { key: "formatted", label: "格式化" },
  { key: "escapeBinary", label: "转义字节（\\xNN）" },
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
const visibleLegendLayers = computed(() =>
  modes.incrementalOnly ? props.revisions.slice(1) : props.revisions,
);

watch([scopeStart, scopeEnd, () => props.selectedLayer.revision], () => {
  const offsetFromStart = Math.max(0, props.selectedLayer.byteStart - scopeStart.value);
  segment.value = Math.floor(offsetFromStart / BYTES_PER_SEGMENT);
});

interface FormattedSectionMeta {
  layer?: PdfRevisionLayer;
  startLine: number;
  endLine: number;
  firstLineLength: number;
  lastLineLength: number;
  startsLayer: boolean;
}

const formattedView = computed(() => {
  const start = segmentStart.value;
  const end = segmentEnd.value;
  const formatOptions = {
    annotated: modes.annotated,
    formatted: modes.formatted,
    escapeBinary: modes.escapeBinary,
  };

  function formatRange(from: number, to: number): string {
    // Match Monaco's line breaks when unescaped bytes contain CR.
    return formatRevisionStream(props.bytes, from, to, formatOptions).replace(/\r\n?/g, "\n");
  }

  if (!modes.inline) {
    const text = formatRange(start, end);
    const lines = text.split("\n");
    return {
      text,
      lineCount: lines.length,
      lastLineLength: lines[lines.length - 1]?.length ?? 0,
      sections: [] as FormattedSectionMeta[],
    };
  }

  const sections: string[] = [];
  const sectionMetas: FormattedSectionMeta[] = [];
  let nextLine = 1;
  let cursor = start;

  function appendSection(stop: number, layer?: PdfRevisionLayer) {
    if (stop <= cursor) return;
    const label = layer ? `第 ${layer.revision} 层 · ${layer.label}` : "未识别修订层";
    const body = formatRange(cursor, stop).replace(/\n$/, "");
    const section = modes.annotated ? `── ${label} ──\n${body}` : body;
    const sectionLines = section.split("\n");
    const lineCount = sectionLines.length;
    const firstLineLength = sectionLines[0]?.length ?? 0;
    const lastLineLength = sectionLines[lineCount - 1]?.length ?? 0;
    sections.push(section);
    sectionMetas.push({
      layer,
      startLine: nextLine,
      endLine: nextLine + lineCount - 1,
      firstLineLength,
      lastLineLength,
      startsLayer: layer !== undefined && cursor === layer.byteStart,
    });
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
  return {
    text: sections.join("\n"),
    lineCount: nextLine - 1,
    lastLineLength: sectionMetas.at(-1)?.lastLineLength ?? 0,
    sections: sectionMetas,
  };
});

const decorationState = computed(() => {
  const view = formattedView.value;
  const decorations: editor.IModelDeltaDecoration[] = [];
  let revealLine: number | undefined;

  if (!modes.inline) {
    if (view.lineCount > 0) {
      const slotClass = revisionSlotClass(props.selectedLayer.revision);
      decorations.push({
        range: {
          startLineNumber: 1,
          endLineNumber: view.lineCount,
          startColumn: 1,
          endColumn: view.lastLineLength + 1,
        },
        options: {
          isWholeLine: true,
          linesDecorationsClassName: `zpdf-rev-gutter zpdf-rev-gutter-selected ${slotClass}`,
        },
      });
    }
    return { decorations, revealLine };
  }

  for (const section of view.sections) {
    const revision = section.layer?.revision;
    const selected = revision === props.selectedLayer.revision;
    const slotClass = revisionSlotClass(revision);
    const color = getRevisionColor(revision);

    decorations.push({
      range: {
        startLineNumber: section.startLine,
        endLineNumber: section.endLine,
        startColumn: 1,
        endColumn: section.lastLineLength + 1,
      },
      options: {
        isWholeLine: true,
        className: `${selected ? "zpdf-rev-line zpdf-rev-line-selected" : "zpdf-rev-line"} ${slotClass}`,
        linesDecorationsClassName: `${selected ? "zpdf-rev-gutter zpdf-rev-gutter-selected" : "zpdf-rev-gutter"} ${slotClass}`,
        overviewRuler: {
          color: selected ? color.rulerActiveLight : color.rulerMutedLight,
          darkColor: selected ? color.rulerActiveDark : color.rulerMutedDark,
          position: OVERVIEW_RULER_FULL,
        },
      },
    });

    if (section.startLine > 1 || selected) {
      decorations.push({
        range: {
          startLineNumber: section.startLine,
          endLineNumber: section.startLine,
          startColumn: 1,
          endColumn: section.firstLineLength + 1,
        },
        options: {
          isWholeLine: true,
          className: `${selected ? "zpdf-rev-section-start zpdf-rev-line-selected" : "zpdf-rev-section-start"} ${slotClass}`,
        },
      });
    }

    if (selected) {
      decorations.push({
        range: {
          startLineNumber: section.endLine,
          endLineNumber: section.endLine,
          startColumn: 1,
          endColumn: section.lastLineLength + 1,
        },
        options: {
          isWholeLine: true,
          className: `zpdf-rev-section-end zpdf-rev-line-selected ${slotClass}`,
        },
      });
    }

    if (modes.annotated && section.firstLineLength > 0) {
      decorations.push({
        range: {
          startLineNumber: section.startLine,
          endLineNumber: section.startLine,
          startColumn: 1,
          endColumn: section.firstLineLength + 1,
        },
        options: {
          inlineClassName: `zpdf-rev-header-text ${slotClass}`,
        },
      });
    }

    if (selected && section.startsLayer) {
      revealLine = section.startLine;
    }
  }

  return { decorations, revealLine };
});
</script>

<template>
  <section
    class="flex min-h-52 min-w-0 flex-1 flex-col gap-1.5 border-t border-foreground/[0.07] pt-2"
    aria-label="修订层文件流"
  >
    <div class="flex shrink-0 flex-wrap items-center justify-between gap-1.5">
      <h4 class="inline-flex items-center gap-1.5 text-[11px] font-medium text-foreground">
        <span
          v-if="!modes.inline"
          class="size-2 shrink-0 rounded-full bg-[var(--zpdf-rev-accent)]"
          :class="revisionSlotClass(selectedLayer.revision)"
          aria-hidden="true"
        />
        {{ title }}
      </h4>
    </div>
    <CodePreview
      :text="formattedView.text"
      :title="title"
      language="plaintext"
      :decorations="decorationState.decorations"
      :reveal-line="decorationState.revealLine"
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
        v-if="modes.inline && visibleLegendLayers.length > 0"
        class="inline-flex flex-wrap items-center gap-1"
        role="group"
        aria-label="修订层颜色图例与切换"
      >
        <button
          v-for="layer in visibleLegendLayers"
          :key="`legend-${layer.revision}`"
          type="button"
          :title="`第 ${layer.revision} 层 · ${layer.label}`"
          :aria-pressed="layer.revision === selectedLayer.revision"
          class="inline-flex h-5 items-center gap-1 rounded-full border px-1.5 font-mono text-[10px] tabular-nums transition-colors duration-150 focus-visible:outline-2 focus-visible:outline-ring"
          :class="[
            revisionSlotClass(layer.revision),
            layer.revision === selectedLayer.revision
              ? 'zpdf-rev-pill-active font-semibold text-foreground'
              : 'border-foreground/[0.08] text-muted-foreground hover:border-foreground/20 hover:text-foreground',
          ]"
          @click="emit('select-layer', layer.revision)"
        >
          <span
            class="size-1.5 shrink-0 rounded-full bg-[var(--zpdf-rev-accent)]"
            aria-hidden="true"
          />
          R{{ layer.revision }}
        </button>
      </div>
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
