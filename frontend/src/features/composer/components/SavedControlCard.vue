<script setup lang="ts">
import { Star, Trash2 } from "@lucide/vue";
import type { SavedControl } from "../types";
import ControlKindBadge from "./ControlKindBadge.vue";

defineProps<{ ctrl: SavedControl; favorite?: boolean }>();
const emit = defineEmits<{ add: []; remove: [] }>();
</script>

<template>
  <div
    draggable="true"
    tabindex="0"
    title="双击添加到画布，或拖到画布"
    class="group flex cursor-grab select-none items-start justify-between gap-1.5 rounded-sm border border-foreground/[0.08] bg-card px-2.5 py-2 transition-colors duration-150 hover:bg-background active:cursor-grabbing focus-visible:outline-2 focus-visible:outline-ring"
    @dblclick="emit('add')"
    @keydown.enter.self="emit('add')"
    @keydown.space.self.prevent="emit('add')"
  >
    <div class="min-w-0 flex-1 space-y-1">
      <div class="flex items-center gap-1.5">
        <ControlKindBadge :kind="ctrl.kind" />
        <span
          class="truncate text-[12px] font-medium tracking-[-0.01em] text-foreground"
          :title="ctrl.label"
        >
          {{ ctrl.label }}
        </span>
      </div>
      <p class="truncate font-mono text-[10px] tabular-nums text-muted-foreground">
        {{ ctrl.name }} · {{ Math.round(ctrl.width) }}×{{ Math.round(ctrl.height) }}pt
      </p>
      <p
        v-if="!favorite && ctrl.sourceTemplate"
        class="truncate text-[10px] text-muted-foreground"
        :title="ctrl.sourceTemplate"
      >
        来源：{{ ctrl.sourceTemplate }}
      </p>
    </div>
    <button
      type="button"
      class="flex size-6 shrink-0 items-center justify-center rounded-[6px] transition-colors duration-150 focus-visible:outline-2 focus-visible:outline-ring"
      :class="
        favorite
          ? 'text-primary hover:bg-primary/10'
          : 'text-muted-foreground opacity-0 pointer-coarse:opacity-100 group-hover:opacity-100 hover:bg-destructive/10 hover:text-destructive focus:opacity-100'
      "
      :title="favorite ? '取消收藏' : '从文件夹移除'"
      :aria-label="favorite ? '取消收藏' : '从文件夹移除控件'"
      @click="emit('remove')"
      @dblclick.stop
    >
      <Star v-if="favorite" class="size-3.5 fill-current" />
      <Trash2 v-else class="size-3" />
    </button>
  </div>
</template>
