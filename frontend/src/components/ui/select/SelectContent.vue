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
          'apple-frosted-white apple-overlay-shadow relative z-50 max-h-72 min-w-32 overflow-hidden rounded-md border border-foreground/[0.08] text-popover-foreground',
          'origin-(--reka-select-content-transform-origin) data-[state=open]:animate-in data-[state=closed]:animate-out data-[state=closed]:fade-out-0 data-[state=open]:fade-in-0 data-[state=closed]:zoom-out-95 data-[state=open]:zoom-in-95 data-[side=bottom]:slide-in-from-top-1 data-[side=left]:slide-in-from-right-1 data-[side=right]:slide-in-from-left-1 data-[side=top]:slide-in-from-bottom-1 duration-150',
          props.class,
        )
      "
    >
      <SelectViewport
        class="p-1"
        :class="position === 'popper' && 'min-w-(--reka-select-trigger-width) w-full'"
      >
        <slot />
      </SelectViewport>
    </SelectContent>
  </SelectPortal>
</template>
