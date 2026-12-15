<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import {
  SelectContent,
  type SelectContentEmits,
  type SelectContentProps,
  SelectPortal,
  SelectViewport,
  useForwardPropsEmits,
} from "reka-ui";
import { computed } from "vue";
import { cn } from "@/lib/utils";

defineOptions({
  inheritAttrs: false,
});

const props = withDefaults(
  defineProps<SelectContentProps & { class?: HTMLAttributes["class"] }>(),
  {
    position: "popper",
    sideOffset: 4,
  },
);
const emits = defineEmits<SelectContentEmits>();

const delegatedProps = computed(() => {
  const { class: _, ...delegated } = props;
  return delegated;
});

const forwarded = useForwardPropsEmits(delegatedProps, emits);
</script>

<template>
  <SelectPortal>
    <SelectContent
      v-bind="{ ...$attrs, ...forwarded }"
      :class="
        cn(
          'apple-frosted-white apple-overlay-shadow apple-select-content relative z-50 max-h-72 min-w-32 overflow-hidden rounded-md border border-foreground/[0.08] text-popover-foreground',
          props.class,
        )
      "
    >
      <SelectViewport
        class="p-1.5"
        :class="position === 'popper' && 'min-w-(--reka-select-trigger-width) w-full'"
      >
        <slot />
      </SelectViewport>
    </SelectContent>
  </SelectPortal>
</template>
