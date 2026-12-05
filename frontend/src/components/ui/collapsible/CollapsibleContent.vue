<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { CollapsibleContent, type CollapsibleContentProps } from "reka-ui";
import { computed } from "vue";
import { cn } from "@/lib/utils";

const props = defineProps<CollapsibleContentProps & { class?: HTMLAttributes["class"] }>();

const delegatedProps = computed(() => {
  const { class: _, ...delegated } = props;
  return delegated;
});
</script>

<template>
  <CollapsibleContent
    v-bind="delegatedProps"
    :class="
      cn(
        'overflow-hidden data-[state=open]:animate-collapsible-down data-[state=closed]:animate-collapsible-up duration-200 motion-reduce:animate-none',
        props.class,
      )
    "
  >
    <slot />
  </CollapsibleContent>
</template>
