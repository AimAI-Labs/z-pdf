<script setup lang="ts">
import { PanelLeftClose, PanelLeftOpen } from "@lucide/vue";
import { computed, toRef, useTemplateRef } from "vue";
import type { PdfDocument } from "@/lib/pdfjs";
import { THUMB_WIDTH, useThumbnailRenderer } from "./useThumbnailRenderer";

const props = defineProps<{
  pdfDocument?: PdfDocument;
  pageCount: number;
  activePage: number;
  open: boolean;
}>();

const emit = defineEmits<{
  select: [pageNumber: number];
  toggle: [];
  close: [];
}>();

const railScroll = useTemplateRef<HTMLElement>("railScroll");

const { thumbHeight, setItemButton, setPaperHost } = useThumbnailRenderer({
  railScroll,
  pdfDocument: toRef(props, "pdfDocument"),
  activePage: toRef(props, "activePage"),
  open: toRef(props, "open"),
});

const pageNumbers = computed(() =>
  Array.from({ length: Math.max(0, props.pageCount) }, (_, index) => index + 1),
);

const isPureXfa = computed(() => props.pdfDocument?.isPureXfa === true);
</script>

<template>
  <div
    class="thumb-backdrop"
    :class="{ 'is-open': open }"
    aria-hidden="true"
    @click="emit('close')"
  ></div>

  <div class="thumb-slot" :class="{ 'is-open': open }">
    <div class="thumb-clip">
      <aside
        class="thumb-panel flex h-full w-[156px] flex-col border-r border-foreground/[0.06] bg-secondary"
        :inert="!open"
        :aria-hidden="!open"
        aria-label="页面缩略图"
      >
        <div
          class="flex h-10 shrink-0 items-center justify-between border-b border-foreground/[0.06] px-3"
        >
          <div class="flex items-baseline gap-1.5">
            <span class="text-[12px] font-semibold tracking-[-0.01em] text-foreground">页面</span>
            <span v-if="pageCount > 0" class="text-[11px] tabular-nums text-muted-foreground">
              {{ pageCount }}
            </span>
          </div>
        </div>

        <div
          v-if="!pdfDocument || pageCount <= 0"
          class="flex flex-1 flex-col items-center gap-3 overflow-hidden px-2.5 py-3"
          role="status"
          aria-label="加载页面中"
        >
          <span class="sr-only">加载页面中…</span>
          <div
            v-for="idx in 3"
            :key="idx"
            class="flex w-full flex-col items-center gap-1.5 p-1"
            aria-hidden="true"
          >
            <div
              class="flex h-[147px] w-[104px] flex-col justify-between rounded-[5px] bg-card p-3 ring-1 ring-foreground/[0.08]"
            >
              <div class="space-y-1.5">
                <div class="h-2 w-12 rounded bg-foreground/[0.08] motion-safe:animate-pulse" />
                <div class="h-1.5 w-full rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                <div class="h-1.5 w-4/5 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                <div class="h-1.5 w-3/5 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
              </div>
              <div class="h-6 w-full rounded bg-foreground/[0.04] motion-safe:animate-pulse" />
            </div>
            <div class="h-4 w-6 rounded-full bg-foreground/[0.06] motion-safe:animate-pulse" />
          </div>
        </div>
        <div
          v-else
          ref="railScroll"
          role="list"
          class="min-h-0 flex-1 overflow-y-auto overscroll-contain px-2.5 py-3"
        >
          <div class="flex flex-col items-center gap-3">
            <button
              v-for="num in pageNumbers"
              :key="num"
              :ref="(el) => setItemButton(num, el)"
              type="button"
              role="listitem"
              :data-thumb-page="num"
              :aria-current="num === activePage ? 'page' : undefined"
              :aria-label="`跳转到第 ${num} 页`"
              class="group flex w-full flex-col items-center gap-1.5 rounded-sm p-1 text-center focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
              :class="{ 'thumb-item-deferred': num > 10 }"
              @click="emit('select', num)"
            >
              <span
                class="relative block overflow-hidden rounded-[5px] bg-card transition-shadow duration-150"
                :class="
                  num === activePage
                    ? 'ring-2 ring-primary ring-offset-2 ring-offset-secondary'
                    : 'ring-1 ring-foreground/[0.08] group-hover:ring-foreground/25'
                "
                :style="{ width: `${THUMB_WIDTH}px`, height: `${thumbHeight(num)}px` }"
              >
                <span
                  v-if="isPureXfa"
                  class="flex size-full flex-col items-center justify-center gap-1.5 bg-card p-3 text-muted-foreground"
                  aria-hidden="true"
                >
                  <span class="h-1.5 w-12 rounded-full bg-foreground/[0.08]"></span>
                  <span class="h-1.5 w-16 rounded-full bg-foreground/[0.06]"></span>
                  <span class="h-1.5 w-10 rounded-full bg-foreground/[0.06]"></span>
                  <span
                    class="mt-1 rounded bg-muted px-1.5 py-0.5 text-[9px] font-medium tracking-wide"
                  >
                    XFA
                  </span>
                </span>
                <span
                  v-else
                  :ref="(el) => setPaperHost(num, el)"
                  class="thumb-paper block size-full"
                ></span>
              </span>
              <span
                class="inline-flex min-w-6 items-center justify-center rounded-full px-2 py-0.5 text-[11px] tabular-nums transition-colors duration-150"
                :class="
                  num === activePage
                    ? 'bg-primary font-semibold text-primary-foreground'
                    : 'text-muted-foreground group-hover:text-foreground'
                "
              >
                {{ num }}
              </span>
            </button>
          </div>
        </div>
      </aside>
    </div>

    <button
      type="button"
      class="thumb-toggle apple-frosted-white apple-overlay-shadow inline-flex size-8 items-center justify-center rounded-[10px] border border-foreground/[0.08] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-card hover:text-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring active:scale-[0.95] motion-reduce:active:scale-100"
      :aria-expanded="open"
      :aria-label="open ? '收起页面缩略图' : '展开页面缩略图'"
      :title="open ? '收起页面缩略图' : '展开页面缩略图'"
      @click="emit('toggle')"
    >
      <PanelLeftClose v-if="open" class="size-4" />
      <PanelLeftOpen v-else class="size-4" />
    </button>
  </div>
</template>

<style scoped>
.thumb-backdrop {
  display: none;
}

.thumb-slot {
  position: relative;
  flex: 0 0 auto;
  width: 0;
  height: 100%;
  z-index: 25;
  transition: width 260ms cubic-bezier(0.22, 1, 0.36, 1);
}

.thumb-slot.is-open {
  width: 156px;
}

.thumb-clip {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
}

.thumb-panel {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  width: 156px;
  opacity: 0;
  visibility: hidden;
  pointer-events: none;
  transition:
    opacity 180ms ease,
    visibility 0s linear 260ms;
}

.thumb-slot.is-open .thumb-panel {
  opacity: 1;
  visibility: visible;
  pointer-events: auto;
  transition:
    opacity 200ms ease,
    visibility 0s linear 0s;
}

.thumb-toggle {
  position: absolute;
  top: 12px;
  left: calc(100% + 10px);
  z-index: 26;
  pointer-events: auto;
}

.thumb-paper :deep(canvas) {
  display: block;
  width: 100%;
  height: 100%;
}

.thumb-item-deferred {
  content-visibility: auto;
  contain-intrinsic-size: auto 176px;
}

@media (max-width: 960px) {
  .thumb-backdrop {
    display: block;
    position: absolute;
    inset: 0;
    z-index: 20;
    background: rgb(29 29 31 / 20%);
    opacity: 0;
    pointer-events: none;
    transition: opacity 220ms ease;
  }

  .thumb-backdrop.is-open {
    opacity: 1;
    pointer-events: auto;
  }

  .thumb-slot {
    position: absolute;
    inset: 0 auto 0 0;
    width: 156px;
    pointer-events: none;
    transform: translate3d(-100%, 0, 0);
    transition: transform 260ms cubic-bezier(0.22, 1, 0.36, 1);
    will-change: transform;
  }

  .thumb-slot.is-open {
    width: 156px;
    transform: translate3d(0, 0, 0);
  }

  .thumb-slot.is-open .thumb-clip {
    box-shadow: var(--apple-overlay-shadow);
  }
}

@media (prefers-reduced-motion: reduce) {
  .thumb-slot,
  .thumb-panel,
  .thumb-backdrop {
    transition: none;
  }
}
</style>
