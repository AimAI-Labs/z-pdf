<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, useTemplateRef, watch } from "vue";

const props = withDefaults(
  defineProps<{
    /** 需要展示的单行文本 */
    text: string;
    /** 悬停提示，默认与 text 相同；仅在文本溢出且未滚动时挂载 */
    title?: string;
    /** 滚动速度，单位像素/秒 */
    speed?: number;
    /** 滚到末尾后的停留时长，单位毫秒 */
    endHold?: number;
  }>(),
  { title: undefined, speed: 90, endHold: 900 },
);

const root = useTemplateRef<HTMLElement>("root");

/** 文本是否超出了容器宽度 */
const overflowed = ref(false);
const scrolling = ref(false);

const showTitle = computed(() =>
  overflowed.value && !scrolling.value ? (props.title ?? props.text) : undefined,
);

let holdTimer: ReturnType<typeof setTimeout> | undefined;
let frame = 0;
let observer: ResizeObserver | undefined;

function prefersReducedMotion(): boolean {
  return (
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
}

/** 浏览器负责把滚动位置夹在合法区间内，这里只取上界，避免按容器宽度手算出现偏差 */
function maxScrollLeft(el: HTMLElement): number {
  return Math.max(0, el.scrollWidth - el.clientWidth);
}

function clearHoldTimer(): void {
  if (holdTimer !== undefined) {
    clearTimeout(holdTimer);
    holdTimer = undefined;
  }
}

function cancelFrame(): void {
  if (frame) {
    cancelAnimationFrame(frame);
    frame = 0;
  }
}

/** 用 rAF 匀速滚动 scrollLeft，时长由距离与速度推导 */
function animateTo(el: HTMLElement, target: number, duration: number, done?: () => void): void {
  cancelFrame();
  const from = el.scrollLeft;
  const delta = target - from;

  if (Math.abs(delta) < 1 || duration <= 0) {
    el.scrollLeft = target;
    done?.();
    return;
  }

  const started = performance.now();
  const step = (now: number): void => {
    const progress = Math.min(1, (now - started) / duration);
    el.scrollLeft = from + delta * progress;
    if (progress < 1) {
      frame = requestAnimationFrame(step);
      return;
    }
    frame = 0;
    done?.();
  };
  frame = requestAnimationFrame(step);
}

function travelDuration(distance: number): number {
  const computed = Math.round((distance / Math.max(20, props.speed)) * 1000);
  return Math.min(6000, Math.max(600, computed));
}

function measure(): void {
  const el = root.value;
  if (!el) return;
  overflowed.value = maxScrollLeft(el) > 1;
  if (!overflowed.value) stop();
}

/** 悬停或聚焦时整段滚到末尾，停留后回弹到开头；不溢出时保持静止 */
function play(): void {
  const el = root.value;
  if (!el || scrolling.value) return;

  const distance = maxScrollLeft(el);
  if (distance <= 1 || prefersReducedMotion()) return;

  clearHoldTimer();
  cancelFrame();
  el.scrollLeft = 0;
  scrolling.value = true;

  const duration = travelDuration(distance);
  animateTo(el, distance, duration, () => {
    holdTimer = setTimeout(() => {
      holdTimer = undefined;
      animateTo(el, 0, Math.max(360, Math.round(duration * 0.55)), () => {
        scrolling.value = false;
      });
    }, props.endHold);
  });
}

/** 指针离开或失焦时结束滚动，从当前位置平滑回到开头 */
function stop(): void {
  clearHoldTimer();
  const el = root.value;
  const wasScrolling = scrolling.value;
  cancelFrame();

  if (!el || !wasScrolling) {
    scrolling.value = false;
    return;
  }

  if (prefersReducedMotion()) {
    el.scrollLeft = 0;
    scrolling.value = false;
    return;
  }

  scrolling.value = false;
  animateTo(el, 0, 180);
}

watch(
  () => props.text,
  () => {
    clearHoldTimer();
    cancelFrame();
    scrolling.value = false;
    if (root.value) root.value.scrollLeft = 0;
    measure();
  },
  { flush: "post" },
);

onMounted(() => {
  measure();
  if (typeof ResizeObserver !== "function") return;
  observer = new ResizeObserver(() => measure());
  if (root.value) observer.observe(root.value);
});

onBeforeUnmount(() => {
  clearHoldTimer();
  cancelFrame();
  observer?.disconnect();
  observer = undefined;
});
</script>

<template>
  <span
    ref="root"
    class="scrolling-text"
    tabindex="-1"
    :data-overflow="overflowed ? 'true' : undefined"
    :data-scrolling="scrolling ? 'true' : undefined"
    :title="showTitle"
    @pointerenter="play"
    @pointerleave="stop"
    @focusin="play"
    @focusout="stop"
  >
    <span class="scrolling-text__content">{{ text }}</span>
  </span>
</template>

<style scoped>
.scrolling-text {
  display: block;
  overflow-x: auto;
  overflow-y: hidden;
  overscroll-behavior-x: contain;
  scrollbar-width: none;
}

.scrolling-text::-webkit-scrollbar {
  display: none;
  width: 0;
  height: 0;
}

.scrolling-text__content {
  display: inline-block;
  white-space: nowrap;
  vertical-align: top;
}

/* 静止时右缘渐隐，提示后面仍有内容；滚动过程中交给完整文本展示 */
.scrolling-text[data-overflow="true"]:not([data-scrolling="true"]) {
  -webkit-mask-image: linear-gradient(to right, #000 calc(100% - 1.25rem), transparent 100%);
  mask-image: linear-gradient(to right, #000 calc(100% - 1.25rem), transparent 100%);
}
</style>
