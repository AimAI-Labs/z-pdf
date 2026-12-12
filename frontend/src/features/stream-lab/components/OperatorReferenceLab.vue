<script setup lang="ts">
import { ArrowRight, Search } from "@lucide/vue";
import { computed, ref } from "vue";
import { ALL_REFERENCE_ITEMS, type ReferenceCategory, type ReferenceItem } from "../data/presets";

const emit = defineEmits<{
  "try-snippet": [payload: { title: string; code: string }];
}>();

const query = ref("");
const activeCategory = ref<ReferenceCategory>("all");

const categories: ReadonlyArray<{ id: ReferenceCategory; label: string }> = [
  { id: "all", label: "全部" },
  { id: "graphics-state", label: "图形状态" },
  { id: "path-build", label: "路径构建" },
  { id: "path-paint", label: "绘制与裁剪" },
  { id: "text", label: "文本排版" },
  { id: "color", label: "色彩" },
  { id: "xobject-marked", label: "外部对象与标记" },
  { id: "dict-key", label: "COS 字典键" },
];

const filteredItems = computed<ReferenceItem[]>(() => {
  const kw = query.value.trim().toLowerCase();
  return ALL_REFERENCE_ITEMS.filter((item) => {
    if (activeCategory.value !== "all" && item.category !== activeCategory.value) {
      return false;
    }
    if (!kw) return true;
    return (
      item.token.toLowerCase().includes(kw) ||
      item.syntax.toLowerCase().includes(kw) ||
      item.description.toLowerCase().includes(kw) ||
      item.categoryLabel.toLowerCase().includes(kw)
    );
  });
});

function handleTry(item: ReferenceItem) {
  if (!item.demoSnippet) return;
  emit("try-snippet", {
    title: `${item.token} (${item.categoryLabel})`,
    code: item.demoSnippet,
  });
}
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col gap-3">
    <!-- 顶部合并搜索栏与筛选芯片 -->
    <div
      class="flex shrink-0 flex-col gap-2 rounded-lg border border-foreground/[0.08] bg-card px-3.5 py-2.5"
    >
      <div class="flex flex-wrap items-center justify-between gap-2.5">
        <div class="relative min-w-[240px] flex-1 max-w-xl">
          <label for="reference-search-input" class="sr-only">搜索 PDF 操作符或字典键</label>
          <Search
            class="pointer-events-none absolute top-1/2 left-3.5 size-3.5 -translate-y-1/2 text-muted-foreground"
            aria-hidden="true"
          />
          <input
            id="reference-search-input"
            v-model="query"
            type="search"
            placeholder="搜索操作符（如 cm / TJ / W）或字典键（如 /ByteRange /Annots）或中文说明…"
            class="h-9 w-full rounded-full border border-foreground/[0.1] bg-background pr-4 pl-9 text-[13px] text-foreground placeholder:text-muted-foreground focus-visible:outline-2 focus-visible:outline-ring"
          />
        </div>
        <span class="text-[12px] tabular-nums text-muted-foreground">
          共 {{ filteredItems.length }} 项
        </span>
      </div>

      <div class="flex flex-wrap items-center gap-1.5" role="group" aria-label="速查分类筛选">
        <button
          v-for="cat in categories"
          :key="cat.id"
          type="button"
          class="rounded-full border px-2.5 py-1 text-[12px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
          :class="
            activeCategory === cat.id
              ? 'border-primary bg-primary/[0.06] font-semibold text-primary ring-1 ring-primary'
              : 'border-foreground/[0.12] bg-card text-foreground hover:border-foreground/25'
          "
          :aria-pressed="activeCategory === cat.id"
          @click="activeCategory = cat.id"
        >
          {{ cat.label }}
        </button>
      </div>
    </div>

    <!-- 速查卡片网格（Apple Store Utility Grid，内部可滚） -->
    <div class="min-h-0 flex-1 overflow-y-auto overscroll-contain pr-0.5">
      <div
        v-if="filteredItems.length === 0"
        class="rounded-lg border border-dashed border-input bg-card px-4 py-12 text-center text-[13px] text-muted-foreground"
      >
        未找到匹配“{{ query }}”的操作符或字典键。
      </div>

      <div v-else class="grid gap-2.5 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
        <article
          v-for="item in filteredItems"
          :key="item.id"
          class="flex flex-col justify-between gap-2.5 rounded-lg border border-foreground/[0.08] bg-card p-3.5 transition-colors duration-150 hover:border-foreground/[0.18]"
        >
          <div class="space-y-2">
            <div class="flex items-baseline justify-between gap-2">
              <code class="font-mono text-[14px] font-semibold text-foreground">
                {{ item.token }}
              </code>
              <span class="text-[11px] text-muted-foreground">{{ item.categoryLabel }}</span>
            </div>

            <div
              class="inline-block rounded-xs bg-primary/[0.06] px-2 py-0.5 font-mono text-[11px] text-primary"
            >
              {{ item.syntax }}
            </div>

            <p class="text-[12px] leading-relaxed text-apple-ink-80">
              {{ item.description }}
            </p>
          </div>

          <div v-if="item.demoSnippet" class="border-t border-foreground/[0.06] pt-2">
            <button
              type="button"
              class="inline-flex items-center gap-1 text-[12px] font-semibold text-primary hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
              @click="handleTry(item)"
            >
              在沙盒中试一试
              <ArrowRight class="size-3" aria-hidden="true" />
            </button>
          </div>
        </article>
      </div>
    </div>
  </div>
</template>
