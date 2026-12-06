<script setup lang="ts">
import { AlertTriangle, Copy } from "@lucide/vue";
import CodePreview from "@/components/ui/CodePreview.vue";
import { Button } from "@/components/ui/button";
import { useClipboardCopy } from "@/lib/clipboard";
import { formatBytes } from "@/lib/format";
import type { StreamPage } from "../api";

defineProps<{
  pageNumber: number;
  currentPage?: StreamPage;
  active: boolean;
}>();

const { copy } = useClipboardCopy({ errorMessage: "复制失败，请手动选中复制。" });
</script>

<template>
  <div class="flex shrink-0 flex-wrap items-center justify-between gap-2 text-[12px]">
    <span class="text-muted-foreground">
      第 {{ pageNumber }} 页原始流
      <template v-if="currentPage?.contentStreamByteLength !== null && currentPage">
        （{{ formatBytes(currentPage.contentStreamByteLength) }}）
      </template>
    </span>
  </div>

  <div
    v-if="currentPage?.contentStreamTruncated"
    class="flex shrink-0 items-start gap-2 rounded-md border border-amber-600/25 bg-amber-50/85 px-3 py-2 text-[12px] text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/10 dark:text-amber-100"
    role="status"
  >
    <AlertTriangle class="mt-0.5 size-3.5 shrink-0 text-amber-700 dark:text-amber-300" />
    <span v-if="currentPage.contentStreamByteLength === null">
      已达到整份 PDF 原始流 512 KiB 展示上限，已跳过第 {{ pageNumber }} 页源码展开以保护内存。
    </span>
    <span v-else>
      第 {{ pageNumber }} 页原始流共
      {{ formatBytes(currentPage.contentStreamByteLength) }}，已按安全上限截断展示前部指令。
    </span>
  </div>

  <div v-if="currentPage?.contentStream" class="flex min-h-0 flex-1 flex-col gap-2">
    <CodePreview
      v-if="active"
      :text="currentPage.contentStream"
      :title="`第 ${pageNumber} 页原始 Content Stream`"
      language="plaintext"
    >
      <Button
        type="button"
        variant="ghost"
        size="xs"
        @click="
          void copy(currentPage.contentStream, undefined, `已复制第 ${pageNumber} 页原始流源码。`)
        "
      >
        <Copy class="size-3" />
        复制源码
      </Button>
    </CodePreview>
  </div>
  <p
    v-else
    class="rounded-md border border-dashed border-input px-3 py-6 text-center text-[12px] text-muted-foreground"
  >
    {{
      currentPage?.contentStreamTruncated
        ? "本页源码未展开。"
        : "当前页没有原始 Content Stream 内容。"
    }}
  </p>
</template>
