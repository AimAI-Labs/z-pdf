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
      class="flex flex-1 flex-col items-center justify-center gap-2 p-6 text-center"
    >
      <Layers class="size-6 text-muted-foreground" />
      <p class="text-[13px] font-medium text-foreground">画布尚无控件</p>
      <p class="text-[12px] leading-relaxed text-muted-foreground">
        从左侧点击或拖拽控件到白纸画布上，即可调整位置、编辑属性并拼装导出为 PDF。
      </p>
    </div>

    <ul v-else class="min-h-0 flex-1 divide-y divide-border overflow-y-auto">
      <li
        v-for="el in items"
        :key="el.instanceId"
        class="flex items-center justify-between gap-2 px-3.5 py-2.5 hover:bg-muted/70"
      >
        <button
          type="button"
          class="flex min-w-0 flex-1 items-center gap-2 text-left"
          @click="emit('select', el.instanceId)"
        >
          <ControlKindBadge :kind="el.kind" />
          <div class="min-w-0 flex-1">
            <div class="truncate text-[12px] font-medium text-foreground">
              {{ el.label || el.name }}
            </div>
            <div class="truncate font-mono text-[10px] text-muted-foreground">
              {{ Math.round(el.x) }},{{ Math.round(el.y) }} · {{ Math.round(el.width) }}×{{
                Math.round(el.height)
              }}
            </div>
          </div>
        </button>
        <button
          type="button"
          class="flex size-7 shrink-0 items-center justify-center rounded-sm text-muted-foreground hover:bg-destructive/10 hover:text-destructive"
          aria-label="删除此控件"
          @click="emit('remove', el.instanceId)"
        >
          <Trash2 class="size-3.5" />
        </button>
      </li>
    </ul>
  </div>
</template>
