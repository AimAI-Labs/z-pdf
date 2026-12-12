<script setup lang="ts">
import {
  AlertTriangle,
  ChevronDown,
  ChevronUp,
  Copy,
  Download,
  Network,
  RefreshCw,
  Search,
  X,
} from "@lucide/vue";
import type { editor } from "monaco-editor";
import { computed, ref, watch } from "vue";
import CodePreview from "@/components/ui/CodePreview.vue";
import { Button } from "@/components/ui/button";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { useClipboardCopy } from "@/lib/clipboard";
import { triggerTextDownload } from "@/lib/download";
import { formatBytes } from "@/lib/format";
import type { PdfRawStreamResult, StreamPage } from "../api";
import {
  buildCosRefDecorations,
  buildCosTargetDecorations,
  findCosObjectOccurrences,
  findCosRefAtPosition,
  parseRawStreamCosRefs,
  pickPreferredCosOccurrenceIndex,
} from "./rawStreamCosRefs";
import { formatRawStreamDisplay } from "./rawStreamFormatter";

// 使用字面量避免运行时引用 Monaco enum（遵守 erasableSyntaxOnly 约束）
const MOUSE_TARGET_CONTENT_TEXT = 6;

const props = defineProps<{
  pageNumber: number;
  filename: string;
  currentPage?: StreamPage;
  rawStream?: PdfRawStreamResult;
  rawLoading: boolean;
  rawError: string;
  active: boolean;
  targetCosRef?: { objRef: string; token: number } | null;
}>();

const emit = defineEmits<{
  retry: [];
  "open-cos-ref": [objRef: string];
}>();

type RawScope = "ALL" | "PAGE";
const scope = ref<RawScope>("ALL");
const showAnnotated = ref(false);
const showFormatted = ref(false);
const drawerOpen = ref(false);
const cosListOpen = ref(false);
const cosFilter = ref("");
const lastHandledTargetToken = ref(0);
const locatedObjRef = ref<string | null>(null);
const locatedMatchIndex = ref(0);
const revealToken = ref(0);
const { copy } = useClipboardCopy({ errorMessage: "复制失败，请手动选中复制。" });

const fullDocumentText = computed(() => {
  const raw = props.rawStream;
  if (!raw) return "";
  const parts = [raw.documentHeader, ...raw.pages.map((p) => p.content)].filter(Boolean);
  return parts.join("\n");
});

const rawPageSection = computed(() =>
  props.rawStream?.pages.find((item) => item.pageNumber === props.pageNumber),
);

const rawSource = computed<{ text: string; contentStreamOnly: boolean }>(() => {
  if (scope.value === "ALL") {
    return { text: fullDocumentText.value, contentStreamOnly: false };
  }
  if (rawPageSection.value?.content) {
    return { text: rawPageSection.value.content, contentStreamOnly: false };
  }
  return { text: props.currentPage?.contentStream || "", contentStreamOnly: true };
});

const displayedText = computed(() =>
  formatRawStreamDisplay(rawSource.value.text, {
    annotated: showAnnotated.value,
    formatted: showFormatted.value,
    contentStreamOnly: rawSource.value.contentStreamOnly,
  }),
);

const modeLabel = computed(() => {
  if (showFormatted.value && showAnnotated.value) return "格式化与注释流";
  if (showFormatted.value) return "格式化流";
  if (showAnnotated.value) return "带注释流";
  return "原始流";
});

const modeFileSuffix = computed(() => {
  if (showFormatted.value && showAnnotated.value) return "formatted-annotated";
  if (showFormatted.value) return "formatted";
  if (showAnnotated.value) return "annotated";
  return "raw";
});

const displayedTitle = computed(() =>
  scope.value === "ALL"
    ? `整份 PDF 原始结构与 Content Stream（${modeLabel.value}）`
    : `第 ${props.pageNumber} 页原始 Content Stream（${modeLabel.value}）`,
);

const parsedCos = computed(() =>
  parseRawStreamCosRefs(displayedText.value, rawSource.value.contentStreamOnly),
);
const cosDecorations = computed(() => buildCosRefDecorations(parsedCos.value.decorationSpans));
const locatedMatches = computed(() =>
  locatedObjRef.value ? findCosObjectOccurrences(parsedCos.value, locatedObjRef.value) : [],
);
const activeLocatedSpan = computed(() => locatedMatches.value[locatedMatchIndex.value]);
const revealLine = computed(() => activeLocatedSpan.value?.lineNumber);
const mergedDecorations = computed(() => [
  ...cosDecorations.value,
  ...buildCosTargetDecorations(activeLocatedSpan.value),
]);
const filteredCosObjects = computed(() => {
  const kw = cosFilter.value.trim().toLowerCase();
  if (!kw) return parsedCos.value.objects;
  return parsedCos.value.objects.filter((item) => {
    if (item.objRef.toLowerCase().includes(kw)) return true;
    if (String(item.objNum).includes(kw)) return true;
    return item.label ? item.label.toLowerCase().includes(kw) : false;
  });
});

watch(cosListOpen, (open) => {
  if (!open) {
    cosFilter.value = "";
  }
});

watch(
  () => props.rawStream?.sha256,
  () => {
    locatedObjRef.value = null;
    locatedMatchIndex.value = 0;
  },
);

watch(
  () => locatedMatches.value.length,
  (len) => {
    if (len === 0) {
      locatedMatchIndex.value = 0;
    } else if (locatedMatchIndex.value >= len) {
      locatedMatchIndex.value = 0;
    }
  },
);

watch(
  [
    () => props.targetCosRef,
    () => props.rawStream,
    () => props.rawLoading,
    () => props.rawError,
    () => props.active,
  ],
  ([target, rawStream, , rawError, active]) => {
    if (!target || target.token === lastHandledTargetToken.value || !active) return;
    if (rawError && !rawStream) {
      lastHandledTargetToken.value = target.token;
      return;
    }
    if (!rawStream) return;

    const localMatches = findCosObjectOccurrences(parsedCos.value, target.objRef);
    if (localMatches.length > 0) {
      lastHandledTargetToken.value = target.token;
      locatedObjRef.value = target.objRef;
      locatedMatchIndex.value = pickPreferredCosOccurrenceIndex(localMatches);
      revealToken.value += 1;
      return;
    }

    if (scope.value === "PAGE" && fullDocumentText.value) {
      const fullFormatted = formatRawStreamDisplay(fullDocumentText.value, {
        annotated: showAnnotated.value,
        formatted: showFormatted.value,
        contentStreamOnly: false,
      });
      const fullParsed = parseRawStreamCosRefs(fullFormatted, false);
      const fullMatches = findCosObjectOccurrences(fullParsed, target.objRef);
      if (fullMatches.length > 0) {
        scope.value = "ALL";
        lastHandledTargetToken.value = target.token;
        locatedObjRef.value = target.objRef;
        locatedMatchIndex.value = pickPreferredCosOccurrenceIndex(fullMatches);
        revealToken.value += 1;
        return;
      }
    }

    lastHandledTargetToken.value = target.token;
    locatedObjRef.value = null;
    toast.info(
      `当前原始 Content Stream 未导出对象 ${target.objRef}（仅包含文档根字典、页面、内容流、Form XObject 与批注/签名相关对象）。`,
    );
  },
  { immediate: true },
);

function stepLocatedMatch(delta: number) {
  const len = locatedMatches.value.length;
  if (len === 0) return;
  locatedMatchIndex.value = (((locatedMatchIndex.value + delta) % len) + len) % len;
  revealToken.value += 1;
}

function jumpToCosObject(objRef: string) {
  cosListOpen.value = false;
  drawerOpen.value = false;
  emit("open-cos-ref", objRef);
}

function handleEditorMouseDown(event: editor.IEditorMouseEvent) {
  if (!event.event.leftButton) return;
  if ((event.target.type as number) !== MOUSE_TARGET_CONTENT_TEXT) return;
  const pos = event.target.position;
  if (!pos) return;
  const hit = findCosRefAtPosition(parsedCos.value, pos.lineNumber, pos.column);
  if (hit) {
    jumpToCosObject(hit.objRef);
  }
}

function downloadRawText() {
  if (!displayedText.value) return;
  const base = props.filename.replace(/\.pdf$/i, "") || "document";
  const scopeSuffix = scope.value === "ALL" ? "full-stream" : `page-${props.pageNumber}-stream`;
  triggerTextDownload(displayedText.value, `${base}-${scopeSuffix}-${modeFileSuffix.value}.txt`);
}
</script>

<template>
  <div class="flex shrink-0 flex-wrap items-center justify-between gap-2 text-[12px]">
    <div class="inline-flex items-center gap-1" role="group" aria-label="原始流范围">
      <Button
        type="button"
        size="xs"
        :variant="scope === 'ALL' ? 'default' : 'outline'"
        @click="scope = 'ALL'"
      >
        整份 PDF（完整）
      </Button>
      <Button
        type="button"
        size="xs"
        :variant="scope === 'PAGE' ? 'default' : 'outline'"
        @click="scope = 'PAGE'"
      >
        仅第 {{ pageNumber }} 页
      </Button>
    </div>

    <span v-if="rawStream" class="text-[11px] tabular-nums text-muted-foreground">
      {{ rawStream.pageCount }} 页 · {{ rawStream.totalObjects.toLocaleString() }} 对象 ·
      {{ rawStream.totalStreams.toLocaleString() }} 流 · {{ formatBytes(rawStream.totalChars) }}
    </span>
  </div>

  <p
    v-if="rawLoading && !rawStream"
    class="rounded-md border border-foreground/[0.08] bg-background px-3 py-6 text-center text-[12px] text-muted-foreground"
    role="status"
  >
    正在提取整份 PDF 完整原始结构与 Content Stream…
  </p>

  <div
    v-else-if="rawError && !rawStream"
    class="space-y-2 rounded-md border border-destructive/25 bg-destructive/[0.05] px-3 py-3 text-[12px] text-destructive"
    role="alert"
  >
    <p>{{ rawError }}</p>
    <Button type="button" variant="outline" size="xs" @click="emit('retry')">
      <RefreshCw class="size-3" />
      重试提取
    </Button>
  </div>

  <template v-else>
    <div
      v-if="rawStream?.truncated"
      class="flex shrink-0 items-start gap-2 rounded-md border border-amber-600/25 bg-amber-50/85 px-3 py-2 text-[12px] text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/10 dark:text-amber-100"
      role="status"
    >
      <AlertTriangle class="mt-0.5 size-3.5 shrink-0 text-amber-700 dark:text-amber-300" />
      <span>
        文档原始流体积超过 16 MiB 安全展示上限，已按安全上限截取前部完整文本（已导出
        {{ formatBytes(rawStream.totalChars) }}）。
      </span>
    </div>

    <div
      v-if="scope === 'PAGE' && rawPageSection"
      class="flex shrink-0 flex-wrap gap-2 text-[11px] tabular-nums text-muted-foreground"
    >
      <span>内容流 {{ rawPageSection.contentStreamCount }}</span>
      <span>Form XObject {{ rawPageSection.formXObjectCount }}</span>
      <span>批注/控件 {{ rawPageSection.annotationCount }}</span>
      <span>解码体积 {{ formatBytes(rawPageSection.byteLength) }}</span>
    </div>

    <div v-if="displayedText" class="flex min-h-0 flex-1 flex-col gap-2">
      <div
        v-if="locatedObjRef && activeLocatedSpan"
        class="flex shrink-0 flex-wrap items-center justify-between gap-2 rounded-md border border-primary/25 bg-primary/[0.06] px-2.5 py-1.5 text-[11px]"
        role="status"
      >
        <div class="flex min-w-0 flex-wrap items-center gap-1.5">
          <span class="text-muted-foreground">已定位</span>
          <span class="font-mono font-semibold text-primary">{{ locatedObjRef }}</span>
          <span class="tabular-nums text-muted-foreground">
            第 {{ locatedMatchIndex + 1 }}/{{ locatedMatches.length }} 处 · L{{
              activeLocatedSpan.lineNumber
            }}
            ({{ activeLocatedSpan.kind === "reference" ? "引用" : "定义" }})
          </span>
        </div>
        <div class="flex shrink-0 items-center gap-1">
          <template v-if="locatedMatches.length > 1">
            <Button
              type="button"
              variant="ghost"
              size="xs"
              aria-label="上一处匹配"
              @click="stepLocatedMatch(-1)"
            >
              <ChevronUp class="size-3.5" />
            </Button>
            <Button
              type="button"
              variant="ghost"
              size="xs"
              aria-label="下一处匹配"
              @click="stepLocatedMatch(1)"
            >
              <ChevronDown class="size-3.5" />
            </Button>
          </template>
          <Button type="button" variant="outline" size="xs" @click="jumpToCosObject(locatedObjRef)">
            <Network class="size-3" />
            COS 树
          </Button>
          <button
            type="button"
            class="inline-flex size-6 items-center justify-center rounded-md text-muted-foreground transition-colors hover:bg-muted hover:text-foreground"
            aria-label="清除定位高亮"
            @click="locatedObjRef = null"
          >
            <X class="size-3.5" />
          </button>
        </div>
      </div>

      <CodePreview
        v-if="active"
        v-model:open="drawerOpen"
        :text="displayedText"
        :title="displayedTitle"
        language="plaintext"
        :decorations="mergedDecorations"
        :reveal-line="revealLine"
        :reveal-token="revealToken"
        @mouse-down="handleEditorMouseDown"
      >
        <template v-if="parsedCos.objects.length > 0" #header-left>
          <Popover v-model:open="cosListOpen">
            <PopoverTrigger as-child>
              <Button
                type="button"
                variant="outline"
                size="xs"
                :aria-label="`查看当前源码中的 ${parsedCos.objects.length} 个 COS 对象并跳转`"
              >
                <Network class="size-3" />
                COS 对象 ({{ parsedCos.objects.length }})
              </Button>
            </PopoverTrigger>
            <PopoverContent align="start" class="z-[60] w-72 p-2.5">
              <div class="mb-1.5 flex items-center justify-between gap-2 text-[11px]">
                <span class="font-semibold text-foreground">
                  已解析 COS 对象 ({{ parsedCos.objects.length }})
                </span>
                <span class="text-[10px] text-muted-foreground">点击跳 COS 树</span>
              </div>
              <label v-if="parsedCos.objects.length > 8" class="relative mb-1.5 block">
                <Search
                  class="pointer-events-none absolute left-2 top-1/2 size-3 -translate-y-1/2 text-muted-foreground"
                />
                <input
                  v-model="cosFilter"
                  type="text"
                  placeholder="筛选对象号或键名…"
                  class="h-7 w-full rounded-sm border border-input bg-card pl-7 font-mono text-[11px] text-foreground focus:border-ring focus:outline-none"
                  :class="cosFilter ? 'pr-6' : 'pr-2'"
                />
                <button
                  v-if="cosFilter"
                  type="button"
                  class="absolute right-1 top-1/2 inline-flex size-5 -translate-y-1/2 items-center justify-center rounded-sm text-muted-foreground hover:bg-muted hover:text-foreground"
                  aria-label="清空对象筛选"
                  @click="cosFilter = ''"
                >
                  <X class="size-3" />
                </button>
              </label>
              <p
                v-if="filteredCosObjects.length === 0"
                class="py-3 text-center text-[11px] text-muted-foreground"
              >
                没有匹配的 COS 对象。
              </p>
              <div
                v-else
                class="max-h-64 space-y-0.5 overflow-y-auto overscroll-contain pr-0.5 [scrollbar-gutter:stable]"
              >
                <button
                  v-for="item in filteredCosObjects"
                  :key="item.objRef"
                  type="button"
                  class="flex w-full items-center justify-between gap-2 rounded-md px-2 py-1 text-left text-[11px] transition-colors hover:bg-primary/10 focus-visible:outline-2 focus-visible:outline-ring"
                  @click="jumpToCosObject(item.objRef)"
                >
                  <span class="flex min-w-0 items-center gap-1.5">
                    <span class="shrink-0 font-mono font-semibold text-primary">
                      {{ item.objRef }}
                    </span>
                    <span v-if="item.label" class="min-w-0 truncate text-muted-foreground">
                      {{ item.label }}
                    </span>
                  </span>
                  <span class="shrink-0 font-mono text-[10px] tabular-nums text-muted-foreground">
                    {{ item.count > 1 ? `×${item.count}` : `L${item.firstLine}` }}
                  </span>
                </button>
              </div>
            </PopoverContent>
          </Popover>
          <span class="text-[11px] text-muted-foreground">点击蓝色引用跳 COS 树</span>
        </template>
        <label
          class="inline-flex cursor-pointer items-center gap-1.5 select-none text-[11px] text-muted-foreground hover:text-foreground"
          title="切换是否在 PDF 结构与指令旁显示中文注释"
        >
          <Switch v-model="showAnnotated" aria-label="注释" />
          <span :class="showAnnotated ? 'font-medium text-foreground' : ''">注释</span>
        </label>
        <label
          class="inline-flex cursor-pointer items-center gap-1.5 select-none text-[11px] text-muted-foreground hover:text-foreground"
          title="切换是否按块缩进与字典分行格式化显示"
        >
          <Switch v-model="showFormatted" aria-label="格式化" />
          <span :class="showFormatted ? 'font-medium text-foreground' : ''">格式化</span>
        </label>
        <span aria-hidden="true" class="mx-0.5 h-3.5 w-px bg-border" />
        <Button
          type="button"
          variant="ghost"
          size="xs"
          @click="
            void copy(
              displayedText,
              undefined,
              scope === 'ALL'
                ? `已复制整份 PDF ${modeLabel}源码。`
                : `已复制第 ${pageNumber} 页${modeLabel}源码。`,
            )
          "
        >
          <Copy class="size-3" />
          复制源码
        </Button>
        <Button type="button" variant="ghost" size="xs" @click="downloadRawText">
          <Download class="size-3" />
          下载 .txt
        </Button>
      </CodePreview>
    </div>
    <p
      v-else
      class="rounded-md border border-dashed border-input px-3 py-6 text-center text-[12px] text-muted-foreground"
    >
      当前范围内没有原始 Content Stream 内容。
    </p>
  </template>
</template>

<style>
.monaco-editor .view-overlays {
  isolation: isolate;
}

.monaco-editor .zpdf-cos-ref-token {
  color: #0066cc !important;
  font-weight: 600;
  text-decoration: underline;
  text-decoration-color: rgb(0 102 204 / 45%);
  text-underline-offset: 2px;
  cursor: pointer;
}

.dark .monaco-editor .zpdf-cos-ref-token {
  color: #2997ff !important;
  text-decoration-color: rgb(41 151 255 / 50%);
}

.monaco-editor .zpdf-cos-target-line {
  z-index: -1;
  background: rgb(0 102 204 / 10%);
}

.dark .monaco-editor .zpdf-cos-target-line {
  background: rgb(10 132 255 / 16%);
}

.monaco-editor .zpdf-cos-target-gutter {
  box-shadow: inset 3px 0 0 #0066cc;
}

.dark .monaco-editor .zpdf-cos-target-gutter {
  box-shadow: inset 3px 0 0 #0a84ff;
}

.monaco-editor .zpdf-cos-ref-token-active {
  background: rgb(0 102 204 / 16%);
  border-radius: 2px;
}

.dark .monaco-editor .zpdf-cos-ref-token-active {
  background: rgb(41 151 255 / 24%);
}
</style>
