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
      'inline-flex shrink-0 items-center whitespace-nowrap rounded-[5px] px-1.5 py-0.5 font-semibold leading-none',
      size === 'sm' ? 'text-[10.5px]' : 'text-[10px]',
      CONTROL_KIND_META[kind].badgeClass,
    ]"
  >
    {{ full ? CONTROL_KIND_META[kind].label : CONTROL_KIND_META[kind].shortLabel }}
  </span>
</template>
