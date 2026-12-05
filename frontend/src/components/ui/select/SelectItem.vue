<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { Check } from "@lucide/vue";
import { SelectItem, SelectItemIndicator, type SelectItemProps, SelectItemText } from "reka-ui";
import { computed } from "vue";
import { cn } from "@/lib/utils";

const props = defineProps<SelectItemProps & { class?: HTMLAttributes["class"] }>();

const delegatedProps = computed(() => {
  const { class: _, ...delegated } = props;
  return delegated;
});
</script>

<template>
  <SelectItem
    v-bind="delegatedProps"
    :class="
      cn(
        'relative flex w-full cursor-default select-none items-center rounded-[7px] py-1.5 pr-8 pl-2.5 text-[13px] outline-none transition-colors duration-100 data-highlighted:bg-primary data-highlighted:text-primary-foreground data-disabled:pointer-events-none data-disabled:opacity-45',
        props.class,
      )
    "
  >
    <span class="absolute right-2 flex size-3.5 items-center justify-center">
      <SelectItemIndicator>
        <Check class="size-3.5 text-current" />
      </SelectItemIndicator>
    </span>
    <SelectItemText>
      <slot />
    </SelectItemText>
  </SelectItem>
</template>
