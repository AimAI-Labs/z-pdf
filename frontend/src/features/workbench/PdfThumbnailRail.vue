<script setup lang="ts">
import { PanelLeftClose, PanelLeftOpen } from "@lucide/vue";
import {
  computed,
  nextTick,
  onBeforeUnmount,
  ref,
  shallowRef,
  triggerRef,
  useTemplateRef,
  watch,
  type ComponentPublicInstance,
} from "vue";
import { loadPdfModule, type PdfDocument, type PdfPage } from "./pdfjs";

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

const THUMB_WIDTH = 104;
const MAX_RENDERED_THUMBS = 60;

const railScroll = useTemplateRef<HTMLElement>("railScroll");
const visiblePages = shallowRef(new Set<number>());
const pageHeights = shallowRef(new Map<number, number>());
const fallbackAspectRatio = ref(1.414);

const itemButtons = new Map<number, HTMLButtonElement>();
const paperHosts = new Map<number, HTMLElement>();
const renderedCanvases = new Map<number, HTMLCanvasElement>();
const queuedErrors = new Set<number>();

let observer: IntersectionObserver | undefined;
let renderToken = 0;
let rendering = false;
let activeTask: ReturnType<PdfPage["render"]> | undefined;

const pageNumbers = computed(() =>
  Array.from({ length: Math.max(0, props.pageCount) }, (_, index) => index + 1),
);

const isPureXfa = computed(() => props.pdfDocument?.isPureXfa === true);

function thumbHeight(pageNumber: number) {
  return (
    pageHeights.value.get(pageNumber) ??
    Math.max(80, Math.round(THUMB_WIDTH * fallbackAspectRatio.value))
  );
}

function setItemButton(pageNumber: number, el: Element | ComponentPublicInstance | null) {
  const previous = itemButtons.get(pageNumber);
  if (previous && previous !== el) {
    observer?.unobserve(previous);
    itemButtons.delete(pageNumber);
  }
  if (el instanceof HTMLButtonElement) {
    itemButtons.set(pageNumber, el);
    observer?.observe(el);
  }
}

function setPaperHost(pageNumber: number, el: Element | ComponentPublicInstance | null) {
  if (el instanceof HTMLElement) {
    paperHosts.set(pageNumber, el);
    const existing = renderedCanvases.get(pageNumber);
    if (existing && existing.parentElement !== el) {
      el.replaceChildren(existing);
    }
  } else {
    paperHosts.delete(pageNumber);
  }
}

function releaseCanvas(canvas: HTMLCanvasElement) {
  canvas.width = 0;
  canvas.height = 0;
  canvas.remove();
}

function pauseRenderQueue() {
  renderToken += 1;
  activeTask?.cancel();
  activeTask = undefined;
  rendering = false;
}

function clearRenderedThumbs() {
  pauseRenderQueue();
  for (const canvas of renderedCanvases.values()) {
    releaseCanvas(canvas);
  }
  renderedCanvases.clear();
  for (const host of paperHosts.values()) {
    host.replaceChildren();
  }
  queuedErrors.clear();
}

function evictExcessThumbs() {
  while (renderedCanvases.size > MAX_RENDERED_THUMBS) {
    let victim: number | undefined;
    let maxDistance = -1;
    for (const pageNum of renderedCanvases.keys()) {
      if (visiblePages.value.has(pageNum)) continue;
      const distance = Math.abs(pageNum - props.activePage);
      if (distance > maxDistance) {
        maxDistance = distance;
        victim = pageNum;
      }
    }
    if (victim === undefined) break;
    const canvas = renderedCanvases.get(victim);
    renderedCanvases.delete(victim);
    if (canvas) releaseCanvas(canvas);
    paperHosts.get(victim)?.replaceChildren();
  }
}

function pickNextPage(): number | undefined {
  let bestPage: number | undefined;
  let bestDistance = Number.POSITIVE_INFINITY;
  for (const pageNum of visiblePages.value) {
    if (renderedCanvases.has(pageNum) || queuedErrors.has(pageNum)) continue;
    if (!paperHosts.has(pageNum)) continue;
    const distance = Math.abs(pageNum - props.activePage);
    if (distance < bestDistance) {
      bestDistance = distance;
      bestPage = pageNum;
    }
  }
  return bestPage;
}

async function pumpRenderQueue() {
  if (rendering || !props.open) return;
  const doc = props.pdfDocument;
  if (!doc || doc.isPureXfa) return;

  rendering = true;
  const token = renderToken;

  try {
    const pdf = await loadPdfModule();
    while (token === renderToken && props.open && props.pdfDocument === doc) {
      const nextPage = pickNextPage();
      if (nextPage === undefined) break;
      const host = paperHosts.get(nextPage);
      if (!host) continue;

      let canvas: HTMLCanvasElement | undefined;
      try {
        const page = await doc.getPage(nextPage);
        if (token !== renderToken || !props.open || props.pdfDocument !== doc) break;

        const initial = page.getViewport({ scale: 1 });
        if (!Number.isFinite(initial.width) || initial.width <= 0) {
          queuedErrors.add(nextPage);
          continue;
        }

        const scale = THUMB_WIDTH / initial.width;
        const view = page.getViewport({ scale });
        if (
          !Number.isFinite(view.width) ||
          !Number.isFinite(view.height) ||
          view.width <= 0 ||
          view.height <= 0
        ) {
          queuedErrors.add(nextPage);
          continue;
        }

        const roundedHeight = Math.max(1, Math.round(view.height));
        if (pageHeights.value.get(nextPage) !== roundedHeight) {
          pageHeights.value.set(nextPage, roundedHeight);
          triggerRef(pageHeights);
        }
        if (nextPage === 1 || pageHeights.value.size === 1) {
          fallbackAspectRatio.value = view.height / view.width;
        }

        const dpr = Math.min(window.devicePixelRatio || 1, 2);
        canvas = window.document.createElement("canvas");
        canvas.setAttribute("aria-hidden", "true");
        canvas.width = Math.max(1, Math.round(view.width * dpr));
        canvas.height = Math.max(1, Math.round(view.height * dpr));
        canvas.style.width = `${view.width}px`;
        canvas.style.height = `${view.height}px`;

        const render = page.render({
          canvas,
          viewport: view,
          annotationMode: pdf.AnnotationMode.ENABLE,
          transform: [canvas.width / view.width, 0, 0, canvas.height / view.height, 0, 0],
        });
        activeTask = render;
        await render.promise;
        activeTask = undefined;

        if (token !== renderToken || !props.open || props.pdfDocument !== doc) {
          releaseCanvas(canvas);
          break;
        }

        const currentHost = paperHosts.get(nextPage);
        if (!currentHost) {
          releaseCanvas(canvas);
          continue;
        }
        currentHost.replaceChildren(canvas);
        renderedCanvases.set(nextPage, canvas);
        evictExcessThumbs();
      } catch {
        activeTask = undefined;
        if (canvas) releaseCanvas(canvas);
        if (token === renderToken && props.open && props.pdfDocument === doc) {
          queuedErrors.add(nextPage);
        }
      }
    }
  } finally {
    activeTask = undefined;
    if (token === renderToken) {
      rendering = false;
      if (props.open && pickNextPage() !== undefined) {
        void pumpRenderQueue();
      }
    }
  }
}

watch(
  railScroll,
  (element, _, onCleanup) => {
    if (!element) {
      observer?.disconnect();
      observer = undefined;
      visiblePages.value = new Set();
      return;
    }

    const nextObserver = new IntersectionObserver(
      (entries) => {
        let changed = false;
        const next = new Set(visiblePages.value);
        for (const entry of entries) {
          const pageNum = Number((entry.target as HTMLElement).dataset.thumbPage);
          if (!Number.isInteger(pageNum) || pageNum < 1) continue;
          if (entry.isIntersecting) {
            if (!next.has(pageNum)) {
              next.add(pageNum);
              changed = true;
            }
          } else if (next.delete(pageNum)) {
            changed = true;
          }
        }
        if (changed) {
          visiblePages.value = next;
          void pumpRenderQueue();
        }
      },
      { root: element, rootMargin: "320px 0px" },
    );

    observer = nextObserver;
    for (const button of itemButtons.values()) {
      nextObserver.observe(button);
    }

    onCleanup(() => {
      nextObserver.disconnect();
      if (observer === nextObserver) observer = undefined;
    });
  },
  { flush: "post" },
);

watch(
  () => props.pdfDocument,
  () => {
    clearRenderedThumbs();
    pageHeights.value = new Map();
    fallbackAspectRatio.value = 1.414;
    if (props.open) {
      void nextTick(() => pumpRenderQueue());
    }
  },
);

watch(
  () => props.open,
  (open) => {
    if (!open) {
      pauseRenderQueue();
      return;
    }
    void nextTick(() => {
      itemButtons.get(props.activePage)?.scrollIntoView({ block: "nearest", inline: "nearest" });
      void pumpRenderQueue();
    });
  },
);

watch(
  () => props.activePage,
  (pageNum) => {
    if (!props.open) return;
    void nextTick(() => {
      itemButtons.get(pageNum)?.scrollIntoView({ block: "nearest", inline: "nearest" });
    });
  },
);

onBeforeUnmount(() => {
  observer?.disconnect();
  observer = undefined;
  clearRenderedThumbs();
  itemButtons.clear();
  paperHosts.clear();
});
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
