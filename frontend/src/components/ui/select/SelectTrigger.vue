<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { ChevronDown } from "@lucide/vue";
import { SelectIcon, SelectTrigger, type SelectTriggerProps } from "reka-ui";
import { computed } from "vue";
import { cn } from "@/lib/utils";

const props = defineProps<SelectTriggerProps & { class?: HTMLAttributes["class"] }>();

const delegatedProps = computed(() => {
  const { class: _, ...delegated } = props;
  return delegated;
});
</script>

<template>
  <SelectTrigger
    v-bind="delegatedProps"
    :class="
      cn(
        'group inline-flex h-8.5 w-full items-center justify-between gap-2 rounded-md border border-input bg-card px-2.5 py-1.5 text-sm text-foreground shadow-2xs transition-[color,background-color,border-color,box-shadow] duration-150 hover:border-border hover:bg-accent/50 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring/60 disabled:pointer-events-none disabled:opacity-50 data-placeholder:text-muted-foreground [&>span]:truncate',
        props.class,
      )
    "
  >
    <slot />
    <SelectIcon as-child>
      <ChevronDown
        class="size-4 shrink-0 text-muted-foreground transition-transform duration-150 group-data-[state=open]:rotate-180 motion-reduce:transition-none"
      />
    </SelectIcon>
  </SelectTrigger>
</template>
