<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { TabsIndicator, TabsList, type TabsListProps } from "reka-ui";
import { computed } from "vue";
import { cn } from "@/lib/utils";

const props = defineProps<TabsListProps & { class?: HTMLAttributes["class"] }>();

const delegatedProps = computed(() => {
  const { class: _, ...delegated } = props;
  return delegated;
});
</script>

<template>
  <TabsList
    v-bind="delegatedProps"
    :class="
      cn(
        'relative inline-flex h-9 w-full items-center rounded-lg bg-muted p-1 text-muted-foreground',
        props.class,
      )
    "
  >
    <TabsIndicator
      aria-hidden="true"
      class="pointer-events-none absolute inset-y-1 left-0 z-0 rounded-md bg-card shadow-xs ring-1 ring-slate-950/5 transition-[transform] duration-200 ease-[cubic-bezier(0.16,1,0.3,1)] will-change-transform motion-reduce:transition-none"
      style="
        width: var(--reka-tabs-indicator-size);
        transform: translateX(var(--reka-tabs-indicator-position));
      "
    />
    <slot />
  </TabsList>
</template>
