<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import {
  AlertDialogContent,
  type AlertDialogContentEmits,
  type AlertDialogContentProps,
  AlertDialogOverlay,
  AlertDialogPortal,
  useForwardPropsEmits,
} from "reka-ui";
import { computed } from "vue";
import { cn } from "@/lib/utils";

defineOptions({
  inheritAttrs: false,
});

const props = defineProps<
  AlertDialogContentProps & {
    class?: HTMLAttributes["class"];
    /** 签章确认等关键步骤禁止位移动画，仅允许纯透明度淡入淡出 */
    fadeOnly?: boolean;
  }
>();
const emits = defineEmits<AlertDialogContentEmits>();

const delegatedProps = computed(() => {
  const { class: _, fadeOnly: __, ...delegated } = props;
  return delegated;
});

const forwarded = useForwardPropsEmits(delegatedProps, emits);
</script>

<template>
  <AlertDialogPortal>
    <AlertDialogOverlay
      class="fixed inset-0 z-[60] bg-black/40 backdrop-blur-[4px] data-[state=open]:animate-in data-[state=closed]:animate-out data-[state=closed]:fade-out-0 data-[state=open]:fade-in-0 duration-150"
    />
    <AlertDialogContent
      v-bind="{ ...$attrs, ...forwarded }"
      :class="
        cn(
          'apple-overlay-shadow fixed top-1/2 left-1/2 z-[60] grid grid-cols-1 w-full max-w-[min(26rem,calc(100%-2rem))] max-h-[calc(100dvh-2rem)] -translate-x-1/2 -translate-y-1/2 overflow-y-auto overscroll-contain gap-5 rounded-lg border border-foreground/[0.08] bg-card p-4 sm:p-6 text-card-foreground outline-none',
          'data-[state=open]:animate-in data-[state=closed]:animate-out data-[state=closed]:fade-out-0 data-[state=open]:fade-in-0',
          props.fadeOnly
            ? 'duration-150'
            : 'duration-200 data-[state=closed]:zoom-out-95 data-[state=open]:zoom-in-95',
          props.class,
        )
      "
    >
      <slot />
    </AlertDialogContent>
  </AlertDialogPortal>
</template>
