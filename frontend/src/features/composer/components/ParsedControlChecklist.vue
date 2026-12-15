<script setup lang="ts">
import { CheckSquare, Image, Square } from "@lucide/vue";
import { computed } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import type { ParsedPdfControl, ParsedPdfTemplate, ParseMode } from "../types";
import ControlKindBadge from "./ControlKindBadge.vue";

const props = defineProps<{
  template: ParsedPdfTemplate;
  selectedIds: ReadonlySet<string>;
  reparsing?: boolean;
}>();

const emit = defineEmits<{
  "toggle-all": [];
  "toggle-one": [tempId: string];
  "change-mode": [mode: ParseMode];
}>();

const allControls = computed<readonly ParsedPdfControl[]>(() => props.template.controls ?? []);
const selectedCount = computed(
  () => allControls.value.filter((item) => props.selectedIds.has(item.tempId)).length,
);
const allSelected = computed(
  () => allControls.value.length > 0 && selectedCount.value === allControls.value.length,
);
</script>

<template>
  <div
    class="min-h-0 flex-1 overflow-y-auto px-6 py-5 max-sm:flex-none max-sm:max-h-[50dvh] max-md:min-h-40"
  >
    <div
      v-if="allControls.length === 0"
      class="flex flex-col items-center justify-center gap-3 rounded-lg border border-dashed border-border bg-secondary/40 px-6 py-10 text-center"
    >
      <div
        class="flex size-12 items-center justify-center rounded-full bg-muted text-muted-foreground"
      >
        <Image class="size-5" />
      </div>
      <div class="space-y-1.5">
        <p class="font-display text-[17px] font-semibold tracking-[-0.02em] text-foreground">
          {{
            template.source === "TABLE_CELLS"
              ? "未检测到闭合表格框线"
              : "该 PDF 为纯图片扫描件或未含可拆分文本/线条"
          }}
        </p>
        <p class="max-w-lg text-[13px] leading-relaxed text-muted-foreground">
          {{
            template.source === "TABLE_CELLS"
              ? "当前页面未形成闭合的矢量表格框线，可切换回「智能字段拆分」，或将页面按原尺寸载入为画布参考底图。"
              : `可以将此 PDF 的 ${template.pageCount} 个页面按原尺寸直接铺为画布参考底图（仅驻留当前页面内存，不写入磁盘），对照底图拖放预设控件即可完成复刻并存入项目文件夹。`
          }}
        </p>
      </div>
      <Button
        v-if="template.source === 'TABLE_CELLS'"
        type="button"
        variant="secondary-pill"
        size="xs"
        :disabled="reparsing"
        @click="emit('change-mode', 'AUTO')"
      >
        切换回「智能字段拆分」
      </Button>
    </div>

    <template v-else>
      <div class="mb-3 flex flex-wrap items-center justify-between gap-2">
        <button
          type="button"
          class="inline-flex items-center gap-1.5 rounded-full px-2 py-1 text-[13px] font-medium tracking-[-0.01em] text-primary transition-colors duration-150 hover:bg-primary/[0.07] focus-visible:outline-2 focus-visible:outline-ring"
          @click="emit('toggle-all')"
        >
          <CheckSquare v-if="allSelected" class="size-4" />
          <Square v-else class="size-4" />
          {{ allSelected ? "取消全选" : "全选拆分控件" }}
        </button>
        <span class="text-[12px] tabular-nums text-muted-foreground">
          已选择 {{ selectedCount }} / {{ allControls.length }} 项
        </span>
      </div>

      <ul
        class="divide-y divide-foreground/[0.06] overflow-hidden rounded-lg border border-border bg-card"
      >
        <li
          v-for="item in allControls"
          :key="item.tempId"
          class="flex items-center gap-3 px-4 py-3 transition-colors duration-150 hover:bg-muted/60"
        >
          <input
            :id="`parsed-${item.tempId}`"
            type="checkbox"
            :checked="selectedIds.has(item.tempId)"
            class="size-4 cursor-pointer accent-primary"
            @change="emit('toggle-one', item.tempId)"
          />
          <label
            :for="`parsed-${item.tempId}`"
            class="flex min-w-0 flex-1 cursor-pointer items-center justify-between gap-3"
          >
            <div class="min-w-0 space-y-1">
              <div class="flex items-center gap-2">
                <ControlKindBadge :kind="item.kind" size="sm" />
                <span class="truncate text-[13px] font-medium tracking-[-0.01em] text-foreground">
                  {{ item.label }}
                </span>
                <StatusBadge v-if="item.required" tone="warn">必填</StatusBadge>
              </div>
              <p class="truncate font-mono text-[11px] text-muted-foreground">
                字段名: {{ item.name }}
                <span v-if="item.kind === 'TABLE_BLOCK'">
                  · 含 {{ item.blockTexts?.length ?? 0 }} 段文字 ·
                  {{ item.blockFields?.length ?? 0 }} 个填报项
                </span>
                <span v-else-if="item.options?.length"> · {{ item.options.length }} 个选项 </span>
              </p>
            </div>

            <div class="shrink-0 text-right text-[11px] tabular-nums text-muted-foreground">
              <div>第 {{ item.pageNumber }} 页</div>
              <div>{{ Math.round(item.width) }}×{{ Math.round(item.height) }} pt</div>
            </div>
          </label>
        </li>
      </ul>
    </template>
  </div>
</template>
