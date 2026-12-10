<script setup lang="ts">
import { AlertTriangle, Copy, Download, RefreshCw } from "@lucide/vue";
import { SwitchRoot, SwitchThumb } from "reka-ui";
import { computed, ref } from "vue";
import CodePreview from "@/components/ui/CodePreview.vue";
import { Button } from "@/components/ui/button";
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
    contentStreamOnly: rawSource.value.contentStreamOnly,
  }),
);

const displayedTitle = computed(() => {
  const modeSuffix = showAnnotated.value ? "带注释流" : "完整解析流";
  return scope.value === "ALL"
    ? `整份 PDF 原始结构与 Content Stream（${modeSuffix}）`
    : `第 ${props.pageNumber} 页原始 Content Stream（${modeSuffix}）`;
});

function downloadRawText() {
  if (!displayedText.value) return;
  const base = props.filename.replace(/\.pdf$/i, "") || "document";
  const scopeSuffix = scope.value === "ALL" ? "full-stream" : `page-${props.pageNumber}-stream`;
  const modeSuffix = showAnnotated.value ? "annotated" : "raw";
  triggerTextDownload(displayedText.value, `${base}-${scopeSuffix}-${modeSuffix}.txt`);
}
</script>

<template>
  <div class="flex shrink-0 flex-wrap items-center justify-between gap-2 text-[12px]">
    <div class="flex flex-wrap items-center gap-2.5">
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

      <label
        class="inline-flex cursor-pointer items-center gap-1.5 select-none text-[11px] text-muted-foreground hover:text-foreground"
        title="切换显示方式：关闭为完整解析的原始流，开启为带中文注释的流"
      >
        <SwitchRoot
          v-model="showAnnotated"
          aria-label="切换带注释的数据流"
          class="relative inline-flex h-4 w-7 shrink-0 items-center rounded-full border border-foreground/15 bg-muted transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring data-[state=checked]:border-primary data-[state=checked]:bg-primary"
        >
          <SwitchThumb
            class="block size-3 translate-x-0.5 rounded-full bg-background shadow-xs transition-transform data-[state=checked]:translate-x-3.5"
          />
        </SwitchRoot>
        <span :class="showAnnotated ? 'font-medium text-foreground' : ''">带注释</span>
      </label>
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
        <Button
          type="button"
          variant="ghost"
          size="xs"
          @click="
            void copy(
              displayedText,
              undefined,
              scope === 'ALL'
                ? `已复制整份 PDF ${showAnnotated ? '带注释流源码' : '完整解析流源码'}。`
                : `已复制第 ${pageNumber} 页${showAnnotated ? '带注释流源码' : '完整解析流源码'}。`,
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
