<script setup lang="ts">
import { Copy, Search } from "@lucide/vue";
import type { editor } from "monaco-editor";
import { computed, onMounted, useTemplateRef, watch } from "vue";
import { useMonacoEditor } from "@/components/ui/useMonacoEditor";
import { Button } from "@/components/ui/button";
import { useClipboardCopy } from "@/lib/clipboard";
import type { PdfStructureDocument } from "../engine/pdfStructureModel";

const props = defineProps<{
  doc: PdfStructureDocument;
  selectedSegmentId: string;
}>();

const emit = defineEmits<{
  "select-segment": [segmentId: string];
}>();

// 使用字面量避免运行时引用 Monaco enum（遵守 erasableSyntaxOnly 约束）
const OVERVIEW_RULER_FULL = 7;
const MOUSE_TARGET_CONTENT_TEXT = 6;
const MOUSE_TARGET_CONTENT_EMPTY = 7;

interface RefSpan {
  lineNumber: number;
  startColumn: number;
  endColumn: number;
  token: string;
  targetSegmentId: string;
}

const host = useTemplateRef<HTMLDivElement>("host");
const { copy } = useClipboardCopy({ errorMessage: "复制失败，请手动选中复制。" });

let suppressNextReveal = false;

const fullText = computed(() => props.doc.lines.map((line) => line.text).join("\n"));

const refSpans = computed<RefSpan[]>(() => {
  const spans: RefSpan[] = [];
  for (const line of props.doc.lines) {
    if (line.refs.length === 0) continue;
    const regex = /\b(\d+\s+0\s+R)\b/g;
    let match: RegExpExecArray | null = regex.exec(line.text);
    while (match) {
      const target = line.refs.find((r) => r.token === match![0]);
      if (target) {
        spans.push({
          lineNumber: line.lineNumber,
          startColumn: match.index + 1,
          endColumn: match.index + match[0].length + 1,
          token: match[0],
          targetSegmentId: target.targetSegmentId,
        });
      }
      match = regex.exec(line.text);
    }
  }
  return spans;
});

function formatByteOffset(lineNumber: number): string {
  const line = props.doc.lines[lineNumber - 1];
  if (!line) return String(lineNumber);
  return `+${String(line.byteOffset).padStart(4, "0")}`;
}

function handleEditorMouseDown(event: editor.IEditorMouseEvent) {
  const targetType = event.target.type as number;
  if (targetType !== MOUSE_TARGET_CONTENT_TEXT && targetType !== MOUSE_TARGET_CONTENT_EMPTY) {
    return;
  }
  const pos = event.target.position;
  if (!pos) return;

  const hitRef = refSpans.value.find(
    (span) =>
      span.lineNumber === pos.lineNumber &&
      pos.column >= span.startColumn &&
      pos.column <= span.endColumn,
  );
  if (hitRef) {
    suppressNextReveal = false;
    emit("select-segment", hitRef.targetSegmentId);
    return;
  }

  const hitLine = props.doc.lines[pos.lineNumber - 1];
  if (hitLine && hitLine.segmentId !== props.selectedSegmentId) {
    suppressNextReveal = true;
    emit("select-segment", hitLine.segmentId);
  }
}

const { ready, failed, mount, setModel, updateOptions, setDecorations, find } = useMonacoEditor({
  buildOptions: () => ({
    readOnly: true,
    domReadOnly: true,
    ariaLabel: "最小合法 PDF 物理源码（真实字节偏移）",
    maxTokenizationLineLength: 4000,
    renderLineHighlight: "none",
    glyphMargin: false,
    lineNumbersMinChars: 7,
    lineDecorationsWidth: 10,
    lineNumbers: formatByteOffset,
    contextmenu: false,
    fontSize: 12,
    lineHeight: 20,
    padding: { top: 10, bottom: 10 },
  }),
  onMouseDown: handleEditorMouseDown,
});

const decorationPayload = computed<{
  decorations: editor.IModelDeltaDecoration[];
  revealLine?: number;
}>(() => {
  const decorations: editor.IModelDeltaDecoration[] = [];
  const lines = props.doc.lines;
  let revealLine: number | undefined;

  for (const seg of props.doc.segments) {
    const startLine = lines[seg.lineStart - 1];
    const endLine = lines[seg.lineEnd - 1];
    if (!startLine || !endLine) continue;

    const selected = seg.id === props.selectedSegmentId;
    if (selected) {
      revealLine = seg.lineStart;
      decorations.push({
        range: {
          startLineNumber: seg.lineStart,
          endLineNumber: seg.lineEnd,
          startColumn: 1,
          endColumn: endLine.text.length + 1,
        },
        options: {
          isWholeLine: true,
          className: "zpdf-lab-seg-selected",
          linesDecorationsClassName: "zpdf-lab-seg-gutter",
          overviewRuler: {
            color: "#0066cc",
            darkColor: "#0a84ff",
            position: OVERVIEW_RULER_FULL,
          },
        },
      });
    } else if (props.doc.mode === "incremental" && seg.revision === 2) {
      decorations.push({
        range: {
          startLineNumber: seg.lineStart,
          endLineNumber: seg.lineEnd,
          startColumn: 1,
          endColumn: endLine.text.length + 1,
        },
        options: {
          isWholeLine: true,
          linesDecorationsClassName: "zpdf-lab-rev2-gutter",
        },
      });
    }
  }

  for (const span of refSpans.value) {
    decorations.push({
      range: {
        startLineNumber: span.lineNumber,
        endLineNumber: span.lineNumber,
        startColumn: span.startColumn,
        endColumn: span.endColumn,
      },
      options: {
        inlineClassName: "zpdf-lab-ref-token",
        hoverMessage: { value: `点击跳转到 ${span.token} 定义位置` },
      },
    });
  }

  return { decorations, revealLine };
});

function syncDecorations() {
  if (!ready.value) return;
  const { decorations, revealLine } = decorationPayload.value;
  const targetReveal = suppressNextReveal ? undefined : revealLine;
  suppressNextReveal = false;
  setDecorations(decorations, targetReveal);
}

onMounted(() => {
  if (!host.value) return;
  void mount(host.value, {
    text: () => fullText.value,
    language: "plaintext",
    resetScroll: true,
  });
});

watch(
  () => [props.doc.mode, fullText.value] as const,
  ([, text]) => {
    setModel(text, "plaintext", true);
    updateOptions({ lineNumbers: formatByteOffset });
  },
);

watch([ready, decorationPayload], syncDecorations, { flush: "post" });
</script>

<template>
  <section
    class="flex min-h-0 flex-col overflow-hidden rounded-lg border border-foreground/[0.08] bg-card max-lg:min-h-[400px]"
  >
    <div
      class="flex flex-wrap items-center justify-between gap-2 border-b border-foreground/[0.06] px-3.5 py-2"
    >
      <div class="min-w-0 space-y-0.5">
        <h2 class="font-display text-[14px] font-semibold tracking-[-0.015em] text-foreground">
          最小合法 PDF 物理源码（真实字节偏移）
        </h2>
        <p class="text-[11px] text-muted-foreground">
          点击高亮区块或蓝色引用（如 <code class="font-mono text-primary">3 0 R</code>）定位对象
        </p>
      </div>

      <div class="flex shrink-0 items-center gap-1.5">
        <Button v-if="ready" type="button" variant="ghost" size="xs" @click="find">
          <Search class="size-3.5" aria-hidden="true" />
          查找
        </Button>
        <Button
          type="button"
          variant="ghost"
          size="xs"
          @click="void copy(fullText, undefined, '已复制最小合法 PDF 物理源码。')"
        >
          <Copy class="size-3.5" aria-hidden="true" />
          复制源码
        </Button>
      </div>
    </div>

    <p v-if="!ready && !failed" class="px-3.5 py-3 text-[12px] text-muted-foreground" role="status">
      正在初始化 Monaco 源码编辑器…
    </p>
    <pre
      v-if="failed"
      class="min-h-0 flex-1 overflow-auto overscroll-contain p-3.5 font-mono text-[12px] leading-[1.6] text-foreground"
      >{{ fullText }}</pre>
    <div v-else ref="host" class="min-h-0 w-full flex-1" />
  </section>
</template>

<style>
.monaco-editor .view-overlays {
  isolation: isolate;
}

.monaco-editor .zpdf-lab-seg-selected {
  z-index: -1;
  background: rgb(0 102 204 / 10%);
}

.dark .monaco-editor .zpdf-lab-seg-selected {
  background: rgb(10 132 255 / 16%);
}

.monaco-editor .zpdf-lab-seg-gutter {
  box-shadow: inset 3px 0 0 #0066cc;
}

.dark .monaco-editor .zpdf-lab-seg-gutter {
  box-shadow: inset 3px 0 0 #0a84ff;
}

.monaco-editor .zpdf-lab-rev2-gutter {
  box-shadow: inset 2px 0 0 rgb(0 102 204 / 35%);
}

.dark .monaco-editor .zpdf-lab-rev2-gutter {
  box-shadow: inset 2px 0 0 rgb(10 132 255 / 45%);
}

.monaco-editor .zpdf-lab-ref-token {
  color: #0066cc !important;
  font-weight: 600;
  text-decoration: underline;
  text-decoration-color: rgb(0 102 204 / 45%);
  text-underline-offset: 2px;
  cursor: pointer;
}

.dark .monaco-editor .zpdf-lab-ref-token {
  color: #2997ff !important;
  text-decoration-color: rgb(41 151 255 / 50%);
}
</style>
