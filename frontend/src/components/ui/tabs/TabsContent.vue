<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { TabsContent, type TabsContentProps } from "reka-ui";
import { computed } from "vue";
import { cn } from "@/lib/utils";

const props = defineProps<TabsContentProps & { class?: HTMLAttributes["class"] }>();

const delegatedProps = computed(() => {
  const { class: _, ...delegated } = props;
  return delegated;
});
</script>

<template>
  <TabsContent
    v-bind="delegatedProps"
    :class="
      cn(
        'outline-none data-[state=active]:animate-in data-[state=active]:fade-in-0 duration-150',
        props.class,
      )
    "
  >
    <slot />
  </TabsContent>
</template>
