<script setup lang="ts">
import { Layers, Trash2 } from "@lucide/vue";
import type { CanvasControl } from "../types";
import ControlKindBadge from "./ControlKindBadge.vue";

defineProps<{
  items: readonly CanvasControl[];
}>();

const emit = defineEmits<{
  select: [instanceId: string];
  remove: [instanceId: string];
}>();
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col">
    <div v-if="items.length === 0" class="p-3">
      <div
        class="flex flex-col items-center justify-center gap-2 rounded-md border border-dashed border-input bg-background/70 px-3 py-6 text-center"
      >
        <div
          class="flex size-9 items-center justify-center rounded-full bg-muted text-muted-foreground"
        >
          <Layers class="size-4" />
        </div>
        <p class="text-[12px] font-semibold tracking-[-0.01em] text-foreground">画布尚无控件</p>
        <p class="max-w-[14rem] text-[11px] leading-relaxed text-muted-foreground">
          在控件库中添加控件后，即可调整位置、编辑属性并导出 PDF。
        </p>
      </div>
    </div>

    <ul
      v-else
      class="m-0 min-h-0 flex-1 list-none space-y-1.5 overflow-y-auto overscroll-contain p-2.5 [scrollbar-gutter:stable]"
    >
      <li
        v-for="el in items"
        :key="el.instanceId"
        class="flex items-center justify-between gap-1.5 rounded-sm border border-foreground/[0.08] bg-card px-2.5 py-1.5 transition-colors duration-150 hover:bg-background"
      >
        <button
          type="button"
          class="flex min-w-0 flex-1 items-center gap-2 text-left focus-visible:outline-2 focus-visible:outline-ring"
          @click="emit('select', el.instanceId)"
        >
          <ControlKindBadge :kind="el.kind" />
          <div class="min-w-0 flex-1">
            <div class="truncate text-[12px] font-medium tracking-[-0.01em] text-foreground">
              {{ el.label || el.name }}
            </div>
            <div class="truncate font-mono text-[10px] tabular-nums text-muted-foreground">
              x={{ Math.round(el.x) }}, y={{ Math.round(el.y) }} · {{ Math.round(el.width) }}×{{
                Math.round(el.height)
              }}pt
            </div>
          </div>
        </button>
        <button
          type="button"
          class="flex size-6 shrink-0 items-center justify-center rounded-[6px] text-muted-foreground transition-colors duration-150 hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-ring"
          aria-label="删除此控件"
          @click="emit('remove', el.instanceId)"
        >
          <Trash2 class="size-3" />
        </button>
      </li>
    </ul>
  </div>
</template>
