<script setup lang="ts">
import { CONTROL_KIND_META } from "../presets";
import type { ControlKind } from "../types";

defineProps<{
  kind: ControlKind;
  full?: boolean;
  size?: "xs" | "sm";
}>();
</script>

<template>
  <span
    :class="[
      'inline-flex shrink-0 items-center whitespace-nowrap rounded-full border px-2 py-0.5 text-[11px] font-medium leading-none tracking-[-0.01em]',
      size === 'sm' ? 'text-[11px]' : 'text-[10px]',
      CONTROL_KIND_META[kind].badgeClass,
    ]"
  >
    {{ full ? CONTROL_KIND_META[kind].label : CONTROL_KIND_META[kind].shortLabel }}
  </span>
</template>
