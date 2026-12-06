<script setup lang="ts">
import { computed } from "vue";
import type { Viewport } from "@/lib/pdfjs";

const props = defineProps<{
  viewport: Viewport;
  guidePoint: { x: number; y: number; px: number; py: number };
}>();

const readoutStyle = computed(() => {
  const { px, py } = props.guidePoint;
  const flipX = px > props.viewport.width - 160;
  const flipY = py > props.viewport.height - 40;
  return {
    left: `${px + (flipX ? -10 : 10)}px`,
    top: `${py + (flipY ? -10 : 10)}px`,
    transform: `translate(${flipX ? "-100%" : "0"}, ${flipY ? "-100%" : "0"})`,
  };
});

const readoutText = computed(() => {
  const { x, y } = props.guidePoint;
  return `X ${x.toFixed(1)} · Y ${y.toFixed(1)}`;
});
</script>

<template>
  <span class="guide-line guide-h" :style="{ top: guidePoint.py + 'px' }" aria-hidden="true"></span>
  <span
    class="guide-line guide-v"
    :style="{ left: guidePoint.px + 'px' }"
    aria-hidden="true"
  ></span>
  <span class="guide-readout" :style="readoutStyle" aria-hidden="true">{{ readoutText }}</span>
</template>

<style scoped>
.guide-line {
  position: absolute;
  pointer-events: none;
  background: rgb(0 102 204 / 65%);
}
.guide-h {
  left: 0;
  right: 0;
  height: 1px;
}
.guide-v {
  top: 0;
  bottom: 0;
  width: 1px;
}
.guide-readout {
  position: absolute;
  padding: 2px 8px;
  border-radius: 9999px;
  font-size: 11px;
  line-height: 1.4;
  white-space: nowrap;
  pointer-events: none;
  font-variant-numeric: tabular-nums;
  background: rgb(29 29 31 / 90%);
  color: #ffffff;
}
</style>
