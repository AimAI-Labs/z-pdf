<script setup lang="ts">
import { AlertTriangle, Copy, Download, RefreshCw } from "@lucide/vue";
import { computed, ref } from "vue";
import CodePreview from "@/components/ui/CodePreview.vue";
import { Button } from "@/components/ui/button";
import { Switch } from "@/components/ui/switch";
import { useClipboardCopy } from "@/lib/clipboard";
import { triggerTextDownload } from "@/lib/download";
import { formatBytes } from "@/lib/format";
import type { PdfRawStreamResult, StreamPage } from "../api";
import { formatRawStreamDisplay } from "./rawStreamFormatter";

const props = defineProps<{
  pageNumber: number;
  filename: string;
  currentPage?: StreamPage;
  rawStream?: PdfRawStreamResult;
  rawLoading: boolean;
  rawError: string;
  active: boolean;
}>();

const emit = defineEmits<{
  retry: [];
}>();

type RawScope = "ALL" | "PAGE";
const scope = ref<RawScope>("ALL");
const showAnnotated = ref(false);
const showFormatted = ref(false);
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
      <CodePreview v-if="active" :text="displayedText" :title="displayedTitle" language="plaintext">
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
