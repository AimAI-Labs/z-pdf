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
    <div
      v-if="items.length === 0"
      class="flex flex-1 flex-col items-center justify-center gap-2.5 p-8 text-center"
    >
      <div
        class="flex size-12 items-center justify-center rounded-full bg-muted text-muted-foreground"
      >
        <Layers class="size-5" />
      </div>
      <p class="font-display text-[16px] font-semibold tracking-[-0.02em] text-foreground">
        画布尚无控件
      </p>
      <p class="max-w-[16rem] text-[13px] leading-relaxed text-muted-foreground">
        在控件库中添加控件后，即可调整位置、编辑属性并导出 PDF。
      </p>
    </div>

    <ul v-else class="min-h-0 flex-1 divide-y divide-foreground/[0.06] overflow-y-auto">
      <li
        v-for="el in items"
        :key="el.instanceId"
        class="flex items-center justify-between gap-2 px-4 py-3 transition-colors duration-150 hover:bg-muted/60"
      >
        <button
          type="button"
          class="flex min-w-0 flex-1 items-center gap-2.5 text-left focus-visible:outline-2 focus-visible:outline-ring"
          @click="emit('select', el.instanceId)"
        >
          <ControlKindBadge :kind="el.kind" />
          <div class="min-w-0 flex-1">
            <div class="truncate text-[13px] font-medium tracking-[-0.01em] text-foreground">
              {{ el.label || el.name }}
            </div>
            <div class="truncate font-mono text-[11px] text-muted-foreground">
              {{ Math.round(el.x) }},{{ Math.round(el.y) }} · {{ Math.round(el.width) }}×{{
                Math.round(el.height)
              }}
            </div>
          </div>
        </button>
        <button
          type="button"
          class="flex size-8 shrink-0 items-center justify-center rounded-full text-muted-foreground transition-colors duration-150 hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-ring"
          aria-label="删除此控件"
          @click="emit('remove', el.instanceId)"
        >
          <Trash2 class="size-3.5" />
        </button>
      </li>
    </ul>
  </div>
</template>
