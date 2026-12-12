<script setup lang="ts">
import { Ellipsis } from "@lucide/vue";
import { ref, watch } from "vue";
import { Button } from "@/components/ui/button";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { useCompactLayout } from "@/lib/useCompactLayout";

defineProps<{ label: string }>();

const compact = useCompactLayout();
const open = ref(false);

watch(compact, () => {
  open.value = false;
});
</script>

<template>
  <template v-if="!compact">
    <slot name="settings" />
    <slot />
  </template>
  <Popover v-else v-model:open="open">
    <PopoverTrigger as-child>
      <Button size="icon" type="button" :aria-label="label" :title="label">
        <Ellipsis aria-hidden="true" />
      </Button>
    </PopoverTrigger>
    <PopoverContent
      align="end"
      :collision-padding="8"
      :aria-label="label"
      class="w-80 space-y-2 p-2"
      @open-auto-focus.prevent="($event.target as HTMLElement).focus()"
    >
      <slot name="settings" />
      <div class="toolbar-actions grid gap-1" @click="open = false">
        <slot />
      </div>
    </PopoverContent>
  </Popover>
</template>

<style scoped>
.toolbar-actions > :deep(:is(button, a)) {
  width: 100%;
  min-height: 2.75rem;
  justify-content: flex-start;
  gap: 0.75rem;
  padding-inline: 0.75rem;
  border: 0;
  border-radius: var(--radius);
  font-size: 0.875rem;
}

.toolbar-actions > :deep(:is(button, a))::after {
  content: attr(aria-label);
}
</style>
