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
        'group inline-flex min-h-8.5 w-full items-center justify-between gap-2 rounded-sm border border-input bg-card px-2.5 py-1 text-[13px] text-foreground transition-[color,background-color,border-color,transform] duration-150 hover:border-foreground/25 hover:bg-muted/60 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring active:scale-[0.985] disabled:pointer-events-none disabled:opacity-45 motion-reduce:active:scale-100 data-placeholder:text-muted-foreground [&>span]:truncate',
        props.class,
      )
    "
  >
    <slot />
    <SelectIcon as-child>
      <ChevronDown
        class="size-3.5 shrink-0 text-muted-foreground transition-transform duration-200 ease-[cubic-bezier(0.16,1,0.3,1)] group-data-[state=open]:rotate-180 motion-reduce:transition-none"
      />
    </SelectIcon>
  </SelectTrigger>
</template>
