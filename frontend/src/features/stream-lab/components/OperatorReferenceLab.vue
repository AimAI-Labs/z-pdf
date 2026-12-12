<script setup lang="ts">
import { Play, Search } from "@lucide/vue";
import { computed, ref } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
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
  <div class="flex flex-col gap-4">
    <!-- 搜索与分类筛选栏 -->
    <section class="flex flex-col gap-3 rounded-lg border border-foreground/[0.08] bg-card p-4">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="relative min-w-[240px] flex-1">
          <label for="reference-search-input" class="sr-only">搜索 PDF 操作符或字典键</label>
          <Search
            class="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground"
            aria-hidden="true"
          />
          <input
            id="reference-search-input"
            v-model="query"
            type="search"
            placeholder="搜索操作符（如 cm / TJ / W）或字典键（如 /ByteRange /Annots）或中文说明…"
            class="h-9 w-full rounded-full border border-input bg-background pr-4 pl-9 text-[13px] text-foreground placeholder:text-muted-foreground focus-visible:outline-2 focus-visible:outline-ring"
          />
        </div>
        <StatusBadge class="tabular-nums">共 {{ filteredItems.length }} 项</StatusBadge>
      </div>

      <div class="flex flex-wrap items-center gap-1.5" role="group" aria-label="速查分类筛选">
        <Button
          v-for="cat in categories"
          :key="cat.id"
          type="button"
          size="xs"
          :variant="activeCategory === cat.id ? 'default' : 'outline'"
          :aria-pressed="activeCategory === cat.id"
          @click="activeCategory = cat.id"
        >
          {{ cat.label }}
        </Button>
      </div>
    </section>

    <!-- 速查卡片网格 -->
    <div
      v-if="filteredItems.length === 0"
      class="rounded-lg border border-dashed border-input bg-card px-4 py-10 text-center text-[13px] text-muted-foreground"
    >
      未找到匹配“{{ query }}”的操作符或字典键。
    </div>

    <div v-else class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
      <article
        v-for="item in filteredItems"
        :key="item.id"
        class="flex flex-col justify-between gap-3 rounded-lg border border-foreground/[0.08] bg-card p-4"
      >
        <div class="space-y-2">
          <div class="flex items-center justify-between gap-2">
            <code
              class="rounded-xs bg-primary/12 px-2 py-0.5 font-mono text-[13px] font-semibold text-primary"
            >
              {{ item.token }}
            </code>
            <span class="text-[11px] text-muted-foreground">{{ item.categoryLabel }}</span>
          </div>

          <div
            class="rounded-xs bg-secondary/70 px-2 py-1 font-mono text-[11px] text-foreground/85"
          >
            {{ item.syntax }}
          </div>

          <p class="text-[13px] leading-relaxed text-foreground/90">
            {{ item.description }}
          </p>
        </div>

        <div v-if="item.demoSnippet" class="pt-1">
          <Button type="button" size="xs" variant="secondary-pill" @click="handleTry(item)">
            <Play class="size-3" />
            在沙盒中试一试
          </Button>
        </div>
      </article>
    </div>
  </div>
</template>
