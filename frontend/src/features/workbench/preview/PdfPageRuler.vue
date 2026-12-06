<script setup lang="ts">
import { computed } from "vue";
import { GUIDE_BAND, GUIDE_GUTTER, type RulerTick } from "./pdfCoords";

const props = defineProps<{
  side: "top" | "bottom" | "left" | "right";
  width: number;
  height: number;
  ticks: readonly RulerTick[];
}>();

const isHorizontal = computed(() => props.side === "top" || props.side === "bottom");
</script>

<template>
  <svg
    class="ruler"
    :class="`ruler-${side}`"
    :width="isHorizontal ? width : GUIDE_GUTTER"
    :height="isHorizontal ? GUIDE_BAND : height"
    aria-hidden="true"
  >
    <g v-for="tick in ticks" :key="tick.value">
      <template v-if="side === 'top'">
        <line
          :x1="tick.pixel"
          :x2="tick.pixel"
          :y1="GUIDE_BAND"
          :y2="GUIDE_BAND - (tick.major ? 12 : 6)"
        />
        <text v-if="tick.major" :x="tick.pixel + 3" :y="GUIDE_BAND - 14">{{ tick.label }}</text>
      </template>
      <template v-else-if="side === 'bottom'">
        <line :x1="tick.pixel" :x2="tick.pixel" :y1="0" :y2="tick.major ? 12 : 6" />
        <text v-if="tick.major" :x="tick.pixel + 3" :y="GUIDE_BAND - 4">{{ tick.label }}</text>
      </template>
      <template v-else-if="side === 'left'">
        <line
          :x1="GUIDE_GUTTER"
          :x2="GUIDE_GUTTER - (tick.major ? 12 : 6)"
          :y1="tick.pixel"
          :y2="tick.pixel"
        />
        <text v-if="tick.major" :x="3" :y="tick.pixel - 3">{{ tick.label }}</text>
      </template>
      <template v-else>
        <line :x1="0" :x2="tick.major ? 12 : 6" :y1="tick.pixel" :y2="tick.pixel" />
        <text v-if="tick.major" :x="GUIDE_GUTTER - 3" :y="tick.pixel - 3" text-anchor="end">
          {{ tick.label }}
        </text>
      </template>
    </g>
  </svg>
</template>

<style scoped>
.ruler {
  display: block;
  overflow: visible;
  color: var(--muted-foreground);
}
.ruler line {
  stroke: currentColor;
  stroke-width: 1;
  shape-rendering: crispEdges;
}
.ruler text {
  font-size: 9px;
  line-height: 1;
  fill: currentColor;
  font-variant-numeric: tabular-nums;
}
</style>
