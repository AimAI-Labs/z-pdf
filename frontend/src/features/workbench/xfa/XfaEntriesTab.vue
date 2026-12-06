<script setup lang="ts">
import { Check, Copy, Crosshair, Search, X } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import CodePreview from "@/components/ui/CodePreview.vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import { useClipboardCopy } from "@/lib/clipboard";
import type { PdfXfaResult, XfaEntry } from "../api";

const ENTRIES_PER_PAGE = 75;
const MAX_FIELD_PREVIEW_LENGTH = 240;

const props = defineProps<{
  xfa: PdfXfaResult;
  locatingPath?: string;
  locatedField?: { path: string; page: number };
}>();

const emit = defineEmits<{
  locate: [XfaEntry];
}>();

const entryQuery = ref("");
const hideEmpty = ref(false);
const entryPage = ref(1);
const { copiedKey, copy: copyToClipboard } = useClipboardCopy({
  errorMessage: "复制失败，请手动选中复制。",
});

const filteredEntries = computed(() => {
  const list = props.xfa.entries ?? [];
  const keyword = entryQuery.value.trim().toLowerCase();
  return list.filter((entry) => {
    if (hideEmpty.value && entry.value.trim() === "") return false;
    if (!keyword) return true;
    return (
      entry.path.toLowerCase().includes(keyword) ||
      entry.name.toLowerCase().includes(keyword) ||
      entry.value.toLowerCase().includes(keyword)
    );
  });
});

watch(
  () => props.xfa,
  () => {
    entryQuery.value = "";
  },
);

watch([entryQuery, hideEmpty, () => props.xfa], () => {
  entryPage.value = 1;
});

const entryPageCount = computed(() =>
  Math.max(1, Math.ceil(filteredEntries.value.length / ENTRIES_PER_PAGE)),
);
const visibleEntries = computed(() => {
  const start = (entryPage.value - 1) * ENTRIES_PER_PAGE;
  return filteredEntries.value.slice(start, start + ENTRIES_PER_PAGE);
});
</script>

<template>
  <InfoNotice v-if="xfa.entriesTruncated" tone="warn">
    XFA 字段节点数量超过单文档展示上限，仅展示前
    {{ xfa.entries.length.toLocaleString() }} 条。
  </InfoNotice>

  <div class="space-y-2">
    <div class="relative flex items-center">
      <Search
        class="pointer-events-none absolute left-2.5 size-3.5 text-muted-foreground"
        aria-hidden="true"
      />
      <input
        v-model="entryQuery"
        type="text"
        placeholder="搜索字段路径或值…"
        aria-label="搜索 XFA 字段"
        class="h-8 w-full rounded-sm border border-input bg-background pr-7 pl-8 text-[12px] text-foreground transition-[border-color] duration-150 placeholder:text-muted-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring"
      />
      <button
        v-if="entryQuery"
        type="button"
        class="absolute right-1.5 inline-flex size-5 items-center justify-center rounded-sm text-muted-foreground hover:text-foreground"
        aria-label="清除搜索"
        @click="entryQuery = ''"
      >
        <X class="size-3" />
      </button>
    </div>

    <div
      class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-muted-foreground"
    >
      <label class="inline-flex cursor-pointer items-center gap-1.5 select-none">
        <input v-model="hideEmpty" type="checkbox" class="accent-primary" />
        隐藏空值
      </label>
      <span class="tabular-nums">
        显示 {{ filteredEntries.length }} / {{ xfa.entries.length }} 项
      </span>
    </div>
  </div>

  <nav
    v-if="entryPageCount > 1"
    class="flex items-center justify-end gap-2 text-xs"
    aria-label="XFA 字段分页"
  >
    <Button
      type="button"
      variant="outline"
      size="xs"
      :disabled="entryPage === 1"
      @click="entryPage--"
    >
      上一页
    </Button>
    <span aria-live="polite">{{ entryPage }} / {{ entryPageCount }}</span>
    <Button
      type="button"
      variant="outline"
      size="xs"
      :disabled="entryPage === entryPageCount"
      @click="entryPage++"
    >
      下一页
    </Button>
  </nav>

  <InfoNotice
    v-if="xfa.entries.length === 0"
    tone="neutral"
    description="未从 datasets 中解析出结构化业务字段，可切换至「模板绑定」或「原始 XML」查看。"
  />

  <InfoNotice
    v-else-if="filteredEntries.length === 0"
    tone="neutral"
    description="没有匹配的 XFA 字段。"
  />

  <div
    v-else
    class="divide-y divide-foreground/[0.06] rounded-md border border-foreground/[0.08] bg-background"
  >
    <div
      v-for="entry in visibleEntries"
      :key="entry.path"
      class="group flex items-start justify-between gap-2 px-3 py-2.5"
      :class="{
        'bg-amber-50/80 ring-1 ring-inset ring-amber-500 dark:bg-amber-500/10 dark:ring-amber-400/60':
          locatedField?.path === entry.path,
      }"
    >
      <button
        type="button"
        class="min-w-0 flex-1 space-y-1 rounded-sm text-left outline-none focus-visible:ring-2 focus-visible:ring-ring"
        :aria-label="`定位 ${entry.path}`"
        :aria-busy="locatingPath === entry.path"
        @click="emit('locate', entry)"
      >
        <span class="block font-mono text-[11px] leading-snug break-all text-muted-foreground">
          {{ entry.path }}
        </span>
        <span class="block text-[13px] leading-snug break-words text-foreground">
          {{ entry.value === "" ? "—" : entry.value.slice(0, MAX_FIELD_PREVIEW_LENGTH) }}
          <template v-if="entry.value.length > MAX_FIELD_PREVIEW_LENGTH">…</template>
        </span>
        <span
          class="flex items-center gap-1 text-[11px] text-muted-foreground group-hover:text-foreground"
        >
          <Crosshair class="size-3" />
          {{
            locatingPath === entry.path
              ? "定位中…"
              : locatedField?.path === entry.path
                ? `第 ${locatedField.page} 页`
                : "定位"
          }}
        </span>
      </button>
      <CodePreview
        v-if="entry.value.length > MAX_FIELD_PREVIEW_LENGTH"
        :text="entry.value"
        :title="`字段 ${entry.name}`"
        language="plaintext"
        drawer-only
      >
        <Button
          type="button"
          size="xs"
          variant="outline"
          @click="copyToClipboard(entry.value, entry.path, '已复制字段值')"
        >
          <Copy class="size-3" /> 复制完整值
        </Button>
      </CodePreview>
      <button
        type="button"
        class="mt-0.5 inline-flex size-6 shrink-0 items-center justify-center rounded-sm text-muted-foreground opacity-75 transition-colors hover:bg-card hover:text-foreground hover:opacity-100 focus-visible:opacity-100 focus-visible:outline-2 focus-visible:outline-ring"
        :aria-label="`复制 ${entry.path} 的值`"
        @click="copyToClipboard(entry.value, entry.path, `已复制 ${entry.name} 的值`)"
      >
        <Check
          v-if="copiedKey === entry.path"
          class="size-3.5 text-emerald-600 dark:text-emerald-400"
        />
        <Copy v-else class="size-3.5" />
      </button>
    </div>
  </div>
</template>
