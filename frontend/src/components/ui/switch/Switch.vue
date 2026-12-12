<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { SwitchRoot, SwitchThumb } from "reka-ui";
import { cn } from "@/lib/utils";

const props = defineProps<{
  modelValue: boolean;
  disabled?: boolean;
  ariaLabel?: string;
  class?: HTMLAttributes["class"];
}>();

const emit = defineEmits<{
  "update:modelValue": [value: boolean];
}>();
</script>

<template>
  <SwitchRoot
    :model-value="props.modelValue"
    :disabled="props.disabled"
    :aria-label="props.ariaLabel"
    :class="
      cn(
        'relative inline-flex h-4 w-7 shrink-0 items-center rounded-full bg-foreground/22 p-0.5 shadow-[inset_0_0_0_1px_rgb(0_0_0/0.08)] transition-[background-color,box-shadow] duration-150 motion-reduce:transition-none enabled:hover:bg-foreground/30 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring disabled:cursor-not-allowed disabled:opacity-45 data-[state=checked]:bg-primary data-[state=checked]:shadow-none enabled:data-[state=checked]:hover:bg-primary-focus dark:shadow-[inset_0_0_0_1px_rgb(255_255_255/0.12)]',
        props.class,
      )
    "
    @update:model-value="emit('update:modelValue', $event)"
  >
    <SwitchThumb
      class="pointer-events-none block size-3 translate-x-0 rounded-full bg-white shadow-[0_1px_2px_rgb(0_0_0/0.26),0_0_0_0.5px_rgb(0_0_0/0.08)] transition-transform duration-150 motion-reduce:transition-none data-[state=checked]:translate-x-3"
    />
  </SwitchRoot>
</template>
