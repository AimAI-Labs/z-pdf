<script setup lang="ts">
import { computed } from "vue";
import type { InspectedControl } from "./previewContext";

const props = defineProps<{
  control: InspectedControl;
}>();

function formatNumber(value: number) {
  if (!Number.isFinite(value)) return "—";
  return (Math.round(value * 100) / 100).toString();
}

const geometry = computed(() => {
  const [x1 = 0, y1 = 0, x2 = 0, y2 = 0] = props.control.rect;
  const left = Math.min(x1, x2);
  const bottom = Math.min(y1, y2);
  const width = Math.abs(x2 - x1);
  const height = Math.abs(y2 - y1);
  return {
    left,
    bottom,
    right: left + width,
    top: bottom + height,
    width,
    height,
    centerX: left + width / 2,
    centerY: bottom + height / 2,
  };
});

const isTextRun = computed(() => props.control.source === "text-run");
const isXfa = computed(() => props.control.source === "xfa");
const kindLabel = computed(() => {
  if (isTextRun.value) return "文本切片";
  if (isXfa.value) return "XFA 控件";
  return props.control.kind ?? "未知类型";
});
</script>

<template>
  <div
    class="apple-frosted-white apple-overlay-shadow grid max-w-full gap-1 rounded-[14px] border border-foreground/[0.08] px-3 py-2 text-[11px] leading-relaxed text-foreground"
    role="status"
    aria-live="polite"
  >
    <div class="flex items-center gap-1.5">
      <span
        class="size-2 shrink-0 rounded-full"
        :class="isTextRun ? 'bg-amber-500' : isXfa ? 'bg-violet-600' : 'bg-rose-600'"
        aria-hidden="true"
      ></span>
      <span class="min-w-0 truncate text-[12px] font-semibold tracking-[-0.01em]">
        {{ control.name || "（未命名控件）" }}
      </span>
      <span class="shrink-0 text-muted-foreground">
        {{ kindLabel }} · 第 {{ control.pageNumber }} 页
      </span>
    </div>
    <dl class="grid grid-cols-[auto_1fr] gap-x-2 gap-y-0.5 font-mono tabular-nums">
      <dt class="text-muted-foreground">坐标</dt>
      <dd class="truncate">
        ({{ formatNumber(geometry.left) }}, {{ formatNumber(geometry.bottom) }}) → ({{
          formatNumber(geometry.right)
        }}, {{ formatNumber(geometry.top) }}) pt
      </dd>
      <dt class="text-muted-foreground">宽高</dt>
      <dd>{{ formatNumber(geometry.width) }} × {{ formatNumber(geometry.height) }} pt</dd>
      <dt class="text-muted-foreground">中心</dt>
      <dd>({{ formatNumber(geometry.centerX) }}, {{ formatNumber(geometry.centerY) }}) pt</dd>
      <template v-if="control.fontName">
        <dt class="text-muted-foreground">字体</dt>
        <dd class="truncate">{{ control.fontName }}</dd>
      </template>
    </dl>
  </div>
</template>
