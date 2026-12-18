<script setup lang="ts">
import { CheckSquare, Image, Square } from "@lucide/vue";
import { computed } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import type { ParsedPdfControl } from "../types";
import ControlKindBadge from "./ControlKindBadge.vue";

const props = defineProps<{
  controls: readonly ParsedPdfControl[];
  emptyMessage: string;
  selectedIds: ReadonlySet<string>;
}>();

const emit = defineEmits<{
  "toggle-all": [];
  "toggle-one": [tempId: string];
}>();

const selectedCount = computed(() => props.selectedIds.size);
const allSelected = computed(
  () => props.controls.length > 0 && selectedCount.value === props.controls.length,
);
</script>

<template>
  <div
    class="min-h-0 flex-1 overflow-y-auto overscroll-contain px-5 py-3.5 [scrollbar-gutter:stable] max-sm:flex-none max-sm:max-h-[50dvh] max-md:min-h-40"
  >
    <div
      v-if="controls.length === 0"
      class="flex flex-col items-center justify-center gap-2 rounded-md border border-dashed border-input bg-background/70 px-4 py-7 text-center"
    >
      <div
        class="flex size-9 items-center justify-center rounded-full bg-muted text-muted-foreground"
      >
        <Image class="size-4" />
      </div>
      <p class="text-[12px] text-muted-foreground">{{ emptyMessage }}</p>
    </div>

    <template v-else>
      <div class="mb-2 flex flex-wrap items-center justify-between gap-2">
        <button
          type="button"
          class="inline-flex items-center gap-1.5 rounded-sm px-1.5 py-0.5 text-[12px] font-medium tracking-[-0.01em] text-primary transition-colors duration-150 hover:bg-primary/[0.07] focus-visible:outline-2 focus-visible:outline-ring"
          @click="emit('toggle-all')"
        >
          <CheckSquare v-if="allSelected" class="size-3.5" />
          <Square v-else class="size-3.5" />
          {{ allSelected ? "取消本组全选" : "全选本组" }}
        </button>
        <span class="text-[11px] tabular-nums text-muted-foreground">
          已选择 {{ selectedCount }} / {{ controls.length }} 项
        </span>
      </div>

      <ul
        class="divide-y divide-foreground/[0.06] overflow-hidden rounded-sm border border-foreground/[0.08] bg-card"
      >
        <li
          v-for="item in controls"
          :key="item.tempId"
          class="flex items-center gap-2.5 px-3 py-2 transition-colors duration-150 hover:bg-background"
        >
          <input
            :id="`parsed-${item.tempId}`"
            type="checkbox"
            :checked="selectedIds.has(item.tempId)"
            class="size-3.5 cursor-pointer accent-primary"
            @change="emit('toggle-one', item.tempId)"
          />
          <label
            :for="`parsed-${item.tempId}`"
            class="flex min-w-0 flex-1 cursor-pointer items-center justify-between gap-2.5"
          >
            <div class="min-w-0 space-y-0.5">
              <div class="flex items-center gap-1.5">
                <ControlKindBadge :kind="item.kind" />
                <span class="truncate text-[12px] font-medium tracking-[-0.01em] text-foreground">
                  {{ item.label }}
                </span>
                <StatusBadge v-if="item.required" tone="warn" class="px-1.5 py-0 text-[10px]">
                  必填
                </StatusBadge>
              </div>
              <p class="truncate font-mono text-[10px] text-muted-foreground">
                字段名: {{ item.name }}
                <span v-if="item.kind === 'TABLE_BLOCK'">
                  · 含 {{ item.blockTexts?.length ?? 0 }} 段文字 ·
                  {{ item.blockFields?.length ?? 0 }} 个填报项
                </span>
                <span v-else-if="item.options?.length"> · {{ item.options.length }} 个选项 </span>
              </p>
            </div>

            <div class="shrink-0 text-right font-mono text-[10px] tabular-nums text-muted-foreground">
              <div>P{{ item.pageNumber }}</div>
              <div>{{ Math.round(item.width) }}×{{ Math.round(item.height) }}pt</div>
            </div>
          </label>
        </li>
      </ul>
    </template>
  </div>
</template>
