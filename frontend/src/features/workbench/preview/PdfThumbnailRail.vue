<script setup lang="ts">
import {
  CheckSquare,
  Crop,
  FilePlus2,
  Layers,
  PanelLeftClose,
  PanelLeftOpen,
  RotateCw,
  Scissors,
  Trash2,
} from "@lucide/vue";
import { computed, ref, toRef, useTemplateRef, watch } from "vue";
import type { PdfDocument } from "@/lib/pdfjs";
import type { PageOperateRequest } from "../api";
import { THUMB_WIDTH, useThumbnailRenderer } from "./useThumbnailRenderer";

const props = defineProps<{
  pdfDocument?: PdfDocument;
  pageCount: number;
  activePage: number;
  open: boolean;
  deferRender?: boolean;
  surgeryEnabled?: boolean;
  busy?: boolean;
}>();

const emit = defineEmits<{
  select: [pageNumber: number];
  toggle: [];
  close: [];
  "operate-pages": [request: PageOperateRequest];
  "open-crop": [selectedPages: number[]];
  "open-merge": [];
}>();

const railScroll = useTemplateRef<HTMLElement>("railScroll");

const { thumbHeight, setItemButton, setPaperHost } = useThumbnailRenderer({
  railScroll,
  pdfDocument: toRef(props, "pdfDocument"),
  activePage: toRef(props, "activePage"),
  open: toRef(props, "open"),
  deferRender: computed(() => props.deferRender === true),
});

const pageNumbers = computed(() =>
  Array.from({ length: Math.max(0, props.pageCount) }, (_, index) => index + 1),
);

const isPureXfa = computed(() => props.pdfDocument?.isPureXfa === true);
const manageMode = ref(false);
const selectedPages = ref<number[]>([]);

watch([() => props.pdfDocument, () => props.pageCount, () => props.surgeryEnabled], () => {
  selectedPages.value = [];
  if (!props.surgeryEnabled) {
    manageMode.value = false;
  }
});

const selectedSet = computed(() => new Set(selectedPages.value));
const orderedSelected = computed(() => [...selectedPages.value].sort((a, b) => a - b));

function togglePageSelection(pageNum: number) {
  if (selectedSet.value.has(pageNum)) {
    selectedPages.value = selectedPages.value.filter((p) => p !== pageNum);
  } else {
    selectedPages.value = [...selectedPages.value, pageNum];
  }
}

function handleItemClick(pageNum: number) {
  if (manageMode.value) {
    togglePageSelection(pageNum);
  } else {
    emit("select", pageNum);
  }
}

function toggleSelectAll() {
  if (selectedPages.value.length === props.pageCount) {
    selectedPages.value = [];
  } else {
    selectedPages.value = pageNumbers.value;
  }
}

function extractSelectedPages() {
  if (orderedSelected.value.length === 0 || props.busy) return;
  emit("operate-pages", { pages: orderedSelected.value });
}

function deleteSelectedPages() {
  if (
    orderedSelected.value.length === 0 ||
    orderedSelected.value.length >= props.pageCount ||
    props.busy
  ) {
    return;
  }
  const remaining = pageNumbers.value.filter((p) => !selectedSet.value.has(p));
  emit("operate-pages", { pages: remaining });
}

function rotateSelectedPages() {
  if (orderedSelected.value.length === 0 || props.busy) return;
  const rotations: Record<number, number> = {};
  for (const p of orderedSelected.value) {
    rotations[p] = 90;
  }
  emit("operate-pages", { pages: pageNumbers.value, rotations });
}
</script>

<template>
  <div
    class="thumb-backdrop"
    :class="{ 'is-open': open }"
    aria-hidden="true"
    @click="emit('close')"
  ></div>

  <div class="thumb-slot" :class="{ 'is-open': open }">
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
        <button
          v-if="surgeryEnabled && pageCount > 0"
          type="button"
          class="inline-flex size-6 items-center justify-center rounded-[7px] text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-background hover:text-foreground active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
          :class="{
            'bg-primary text-primary-foreground hover:bg-primary hover:text-primary-foreground':
              manageMode,
          }"
          :aria-pressed="manageMode"
          aria-label="页面管理"
          title="页面手术模式：提取 / 删除 / 旋转 / 裁剪 / 合并"
          @click="manageMode = !manageMode"
        >
          <Scissors class="size-3.5" />
        </button>
      </div>

      <div
        v-if="manageMode && surgeryEnabled && pageCount > 0"
        class="grid gap-1.5 border-b border-foreground/[0.06] bg-card/85 px-2.5 py-2"
      >
        <div class="flex items-center justify-between text-[10px] text-muted-foreground">
          <button
            type="button"
            class="inline-flex items-center gap-1 rounded-[5px] px-1 py-0.5 font-semibold transition-[color,background-color,transform] duration-150 ease-out hover:bg-foreground/[0.05] hover:text-foreground active:scale-[0.96] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
            @click="toggleSelectAll"
          >
            <CheckSquare class="size-3" />
            {{ selectedPages.length === pageCount ? "清空" : "全选" }}
          </button>
          <span class="tabular-nums">已选 {{ selectedPages.length }}</span>
        </div>
        <div class="grid grid-cols-5 gap-1 max-[961px]:[&>button]:h-11">
          <button
            type="button"
            :disabled="busy || selectedPages.length === 0"
            title="仅提取选中页生成新 PDF"
            class="inline-flex h-6 items-center justify-center rounded-[7px] border border-foreground/[0.08] bg-background text-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-35"
            @click="extractSelectedPages"
          >
            <FilePlus2 class="size-3" />
          </button>
          <button
            type="button"
            :disabled="busy || selectedPages.length === 0 || selectedPages.length >= pageCount"
            title="删除选中页（至少保留 1 页）"
            class="inline-flex h-6 items-center justify-center rounded-[7px] border border-foreground/[0.08] bg-background text-destructive transition-[color,background-color,transform] duration-150 ease-out hover:bg-destructive/10 active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-35"
            @click="deleteSelectedPages"
          >
            <Trash2 class="size-3" />
          </button>
          <button
            type="button"
            :disabled="busy || selectedPages.length === 0"
            title="将选中页顺时针旋转 90°"
            class="inline-flex h-6 items-center justify-center rounded-[7px] border border-foreground/[0.08] bg-background text-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-35"
            @click="rotateSelectedPages"
          >
            <RotateCw class="size-3" />
          </button>
          <button
            type="button"
            :disabled="busy"
            title="裁剪页面边距 (CropBox)"
            class="inline-flex h-6 items-center justify-center rounded-[7px] border border-foreground/[0.08] bg-background text-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-35"
            @click="emit('open-crop', orderedSelected)"
          >
            <Crop class="size-3" />
          </button>
          <button
            type="button"
            :disabled="busy"
            title="合并多份本地 PDF"
            class="inline-flex h-6 items-center justify-center rounded-[7px] border border-foreground/[0.08] bg-background text-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-35"
            @click="emit('open-merge')"
          >
            <Layers class="size-3" />
          </button>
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
            :aria-label="manageMode ? `选中第 ${num} 页` : `跳转到第 ${num} 页`"
            class="group flex w-full flex-col items-center gap-1.5 rounded-sm p-1 text-center focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
            :class="{ 'thumb-item-deferred': num > 10 }"
            @click="handleItemClick(num)"
          >
            <span
              class="relative block overflow-hidden rounded-[5px] bg-card transition-shadow duration-150"
              :class="
                manageMode && selectedSet.has(num)
                  ? 'ring-2 ring-primary ring-offset-2 ring-offset-secondary'
                  : num === activePage
                    ? 'ring-2 ring-primary ring-offset-2 ring-offset-secondary'
                    : 'ring-1 ring-foreground/[0.08] group-hover:ring-foreground/25'
              "
              :style="{ width: `${THUMB_WIDTH}px`, height: `${thumbHeight(num)}px` }"
            >
              <span
                v-if="manageMode"
                class="absolute left-1.5 top-1.5 z-10 inline-flex size-4 items-center justify-center rounded-full border text-[10px] font-bold transition-[color,background-color,border-color,transform] duration-150"
                :class="
                  selectedSet.has(num)
                    ? 'scale-100 border-primary bg-primary text-primary-foreground'
                    : 'border-foreground/30 bg-card/90 text-transparent'
                "
                aria-hidden="true"
              >
                ✓
              </span>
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
  position: absolute;
  inset: 0 auto 0 0;
  width: 156px;
  height: 100%;
  z-index: 25;
  pointer-events: none;
  transform: translate3d(-100%, 0, 0);
  transition: transform 260ms cubic-bezier(0.22, 1, 0.36, 1);
  will-change: transform;
}

.thumb-slot.is-open {
  transform: translate3d(0, 0, 0);
}

.thumb-panel {
  width: 156px;
  height: 100%;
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

@media (width < 961px) {
  .thumb-slot,
  .thumb-panel {
    width: min(16rem, 100dvw - 4rem);
  }

  .thumb-toggle {
    width: 44px;
    height: 44px;
    top: 5px;
  }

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

  .thumb-slot.is-open .thumb-panel {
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
