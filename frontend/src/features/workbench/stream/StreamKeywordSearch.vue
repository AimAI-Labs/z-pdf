<script setup lang="ts">
import { ChevronLeft, ChevronRight, Copy, Crosshair, Search, X } from "@lucide/vue";
import { computed } from "vue";
import { Button } from "@/components/ui/button";
import { useClipboardCopy } from "@/lib/clipboard";
import { formatBaselinePosition, type KeywordMatch } from "../streamSearch";

const props = defineProps<{
  keyword: string;
  matches: readonly KeywordMatch[];
  splitPages: readonly number[];
  activeMatchCursor: number;
}>();

const emit = defineEmits<{
  "update:keyword": [value: string];
  "jump-match": [index: number];
  "jump-page": [pageNumber: number];
}>();

const { copy } = useClipboardCopy({ errorMessage: "复制失败，请手动选中复制。" });

const matchedPageCount = computed(
  () => new Set(props.matches.map((match) => match.pageNumber)).size,
);

const focusedMatch = computed<KeywordMatch | undefined>(() => {
  if (props.matches.length === 0) return undefined;
  const bounded = Math.min(props.activeMatchCursor, props.matches.length - 1);
  return props.matches[bounded];
});

function formatNumber(value: number) {
  return Number.isFinite(value) ? value.toFixed(2) : "0.00";
}

function onSearchKeydown(event: KeyboardEvent) {
  if (event.key !== "Enter") return;
  if (event.isComposing || event.keyCode === 229) return;
  event.preventDefault();
  if (props.matches.length === 0) return;
  if (event.shiftKey) emit("jump-match", props.activeMatchCursor - 1);
  else emit("jump-match", props.activeMatchCursor + 1);
}
</script>

<template>
  <section
    class="shrink-0 space-y-2.5 rounded-md border border-foreground/[0.08] bg-background p-3"
    aria-label="关键字定位排查"
  >
    <label
      for="stream-keyword-input"
      class="flex items-center justify-between text-[12px] font-semibold tracking-[-0.01em] text-foreground"
    >
      <span>跨页关键字检索（严格区分大小写与空格）</span>
      <span v-if="keyword" class="font-normal tabular-nums text-muted-foreground">
        {{ matches.length }} 处命中
      </span>
    </label>

    <div class="relative flex items-center">
      <Search
        class="pointer-events-none absolute left-3 size-3.5 text-muted-foreground"
        aria-hidden="true"
      />
      <input
        id="stream-keyword-input"
        type="text"
        :value="keyword"
        placeholder="输入关键字模拟 text.contains(keywords)…"
        class="h-9 w-full rounded-full border border-input bg-card pr-8 pl-9 text-[13px] text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-2 focus:outline-offset-0 focus:outline-ring"
        @input="emit('update:keyword', ($event.target as HTMLInputElement).value)"
        @keydown="onSearchKeydown"
      />
      <button
        v-if="keyword"
        type="button"
        aria-label="清空关键字"
        class="absolute right-2 inline-flex size-5 items-center justify-center rounded-full text-muted-foreground transition-colors hover:bg-foreground/[0.06] hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring"
        @click="emit('update:keyword', '')"
      >
        <X class="size-3.5" />
      </button>
    </div>

    <template v-if="keyword">
      <div v-if="focusedMatch" class="space-y-2">
        <div class="flex flex-wrap items-center justify-between gap-1.5 text-[12px]">
          <span class="tabular-nums text-muted-foreground" role="status">
            共命中 {{ matches.length }} 处（{{ matchedPageCount }} 页）· 当前第
            {{ activeMatchCursor + 1 }}/{{ matches.length }} 处
          </span>
          <div class="flex items-center gap-1">
            <Button type="button" variant="secondary" size="xs" @click="emit('jump-match', 0)">
              <Crosshair class="size-3" />
              定位首个
            </Button>
            <Button
              type="button"
              variant="outline"
              size="xs"
              aria-label="上一处命中"
              :disabled="matches.length <= 1"
              @click="emit('jump-match', activeMatchCursor - 1)"
            >
              <ChevronLeft class="size-3" />
            </Button>
            <Button
              type="button"
              variant="outline"
              size="xs"
              aria-label="下一处命中"
              :disabled="matches.length <= 1"
              @click="emit('jump-match', activeMatchCursor + 1)"
            >
              <ChevronRight class="size-3" />
            </Button>
          </div>
        </div>

        <div
          class="rounded-sm border border-amber-600/25 bg-amber-50/75 p-2.5 text-[11px] dark:border-amber-400/30 dark:bg-amber-500/10"
        >
          <div class="flex items-center justify-between gap-2">
            <span class="font-semibold text-amber-950 dark:text-amber-100">
              基线坐标（第 {{ focusedMatch.pageNumber }} 页 · #{{ focusedMatch.eventIndex }}）
            </span>
            <Button
              type="button"
              variant="ghost"
              size="xs"
              class="min-h-5 px-1.5 text-[11px]"
              @click="
                void copy(formatBaselinePosition(focusedMatch), undefined, '已复制关键字坐标。')
              "
            >
              <Copy class="size-3" />
              复制坐标
            </Button>
          </div>
          <dl
            class="mt-1.5 grid grid-cols-5 gap-1 font-mono text-[11px] tabular-nums text-amber-950 dark:text-amber-100"
          >
            <div class="rounded-[5px] bg-card px-1.5 py-1">
              <dt class="text-[10px] text-muted-foreground">x</dt>
              <dd>{{ formatNumber(focusedMatch.event.baseline.x) }}</dd>
            </div>
            <div class="rounded-[5px] bg-card px-1.5 py-1">
              <dt class="text-[10px] text-muted-foreground">y</dt>
              <dd>{{ formatNumber(focusedMatch.event.baseline.y) }}</dd>
            </div>
            <div class="rounded-[5px] bg-card px-1.5 py-1">
              <dt class="text-[10px] text-muted-foreground">w</dt>
              <dd>{{ formatNumber(focusedMatch.event.baseline.width) }}</dd>
            </div>
            <div class="rounded-[5px] bg-card px-1.5 py-1">
              <dt class="text-[10px] text-muted-foreground">h</dt>
              <dd>{{ formatNumber(focusedMatch.event.baseline.height) }}</dd>
            </div>
            <div class="rounded-[5px] bg-card px-1.5 py-1">
              <dt class="text-[10px] text-muted-foreground">page</dt>
              <dd>{{ focusedMatch.pageNumber }}</dd>
            </div>
          </dl>
        </div>
      </div>

      <div
        v-else-if="splitPages.length > 0"
        class="space-y-1.5 rounded-sm border border-amber-600/25 bg-amber-50/75 px-2.5 py-2 text-[12px] text-amber-950 dark:border-amber-400/30 dark:bg-amber-500/10 dark:text-amber-100"
        role="status"
      >
        <p class="font-semibold">单条 RENDER_TEXT 片段未完整命中，但拼接后存在该关键字：</p>
        <p class="text-[11px] text-amber-900 dark:text-amber-200">
          说明关键字在以下页面的 PDF 内容流中被拆分，导致 <code>text.contains()</code>
          无法直接匹配。
        </p>
        <div class="flex flex-wrap gap-1 pt-0.5">
          <Button
            v-for="splitPage in splitPages"
            :key="splitPage"
            type="button"
            variant="outline"
            size="xs"
            @click="emit('jump-page', splitPage)"
          >
            查看第 {{ splitPage }} 页切片
          </Button>
        </div>
      </div>

      <p v-else class="text-[12px] text-muted-foreground" role="status">
        未在已解析的文本渲染流中找到 “{{ keyword }}”。
      </p>
    </template>
  </section>
</template>
