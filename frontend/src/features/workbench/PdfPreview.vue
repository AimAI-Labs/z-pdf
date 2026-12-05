<script setup lang="ts">
import { ChevronLeft, ChevronRight, Crosshair, Minus, Pin, Plus, Ruler, X } from "@lucide/vue";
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
import { Button } from "@/components/ui/button";
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from "@/components/ui/collapsible";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import InfoNotice, { type InfoNoticeTone } from "@/components/ui/InfoNotice.vue";
import type {
  PdfFormat,
  SignaturePlacement,
  StreamEvent,
  StreamHighlight,
  StreamPage,
  XfaEntry,
} from "./api";
import { findXfaPageField, findXfaTemplatePageField, type XfaPageField } from "./xfaLocate";
import {
  loadDocument,
  loadPdfModule,
  type LoadingTask,
  type PdfDocument,
  type Viewport,
} from "./pdfjs";
import PdfPageView, { type PageMarker } from "./PdfPageView.vue";
import PdfThumbnailRail from "./PdfThumbnailRail.vue";
import {
  MAX_ZOOM,
  MIN_ZOOM,
  WHEEL_ZOOM_THRESHOLD,
  clampZoom,
  formatZoomLabel,
  normalizeWheelDeltaY,
  stepZoom,
} from "./previewZoom";

interface PageRenderState {
  viewport: Viewport | undefined;
  ready: boolean;
}

const props = defineProps<{
  bytes: Uint8Array;
  snapshotKey: string;
  pageNumber: number;
  pageCount?: number;
  pdfFormat?: PdfFormat;
  inspected?: boolean;
  hasSignature?: boolean;
  editable?: boolean;
  markers?: readonly PageMarker[];
  activeField?: string | null;
  placement?: SignaturePlacement;
  placementEnabled?: boolean;
  streamHighlight?: StreamHighlight & { key?: string };
  streamHover?: StreamHighlight & { key?: string };
  streamPages?: readonly StreamPage[];
  streamSyncEnabled?: boolean;
  streamScrollToken?: number;
  streamFlashToken?: number;
  xfaTarget?: XfaPageField & { token: number };
}>();
const emit = defineEmits<{
  page: [number];
  field: [string];
  placement: [SignaturePlacement | undefined];
  loaded: [snapshotKey: string, pageCount: number, dynamicXfa: boolean];
  "stream-hover": [(StreamHighlight & { eventIndex: number }) | undefined];
  "stream-select": [StreamHighlight & { eventIndex: number }];
  "xfa-select": [payload: { pageNumber: number; elementId: string; name: string; somPath: string }];
}>();

const scrollArea = useTemplateRef<HTMLElement>("scrollArea");
const placementToggle = ref<HTMLButtonElement | null>(null);
const coordinateForm = useTemplateRef<HTMLFormElement>("coordinateForm");
const coordinateOpen = ref(false);
const containerVisible = ref(false);
const width = ref(0);
const zoom = ref(1);
const pdfDocument = shallowRef<PdfDocument>();
async function locateXfaField(entry: XfaEntry, snapshotKey: string, isCurrent: () => boolean) {
  const document = pdfDocument.value;
  if (!document?.isPureXfa || snapshotKey !== props.snapshotKey) return;
  return findXfaPageField(
    document,
    entry,
    () => props.snapshotKey === snapshotKey && pdfDocument.value === document && isCurrent(),
  );
}

async function locateXfaTemplateField(
  target: { somPath: string; name: string },
  snapshotKey: string,
  isCurrent: () => boolean,
) {
  const document = pdfDocument.value;
  if (!document?.isPureXfa || snapshotKey !== props.snapshotKey) return;
  return findXfaTemplatePageField(
    document,
    target,
    () => props.snapshotKey === snapshotKey && pdfDocument.value === document && isCurrent(),
  );
}

defineExpose({ locateXfaField, locateXfaTemplateField });
const loadError = ref("");
const xfaFallback = ref(false);
const hasAcroForm = ref(false);
const hasXfa = ref(false);
const pdfVersion = ref("");
const picking = ref(false);
const firstCorner = shallowRef<{ pageNumber: number; coords: readonly [number, number] }>();
const showGuides = ref(true);
const pinGuidesEnabled = ref(false);
const thumbnailsOpen = ref(
  typeof window === "undefined" ? true : window.matchMedia("(min-width: 960px)").matches,
);
const coordinateLabels = ["左边界 X", "下边界 Y", "右边界 X", "上边界 Y"];

const visiblePages = shallowRef(new Set<number>());
const pageStates = shallowRef(new Map<number, PageRenderState>());
const fallbackSize = shallowRef<{ width: number; height: number }>();

const pageSlots = new Map<number, HTMLElement>();
let renderObserver: IntersectionObserver | undefined;
let destroying = Promise.resolve();
let lastEmittedPage: number | undefined;
let suppressScrollSyncUntil = 0;
let scrollRaf = 0;
let railTransitionUntil = 0;

watch(
  () => props.placementEnabled,
  (enabled) => {
    if (!enabled) {
      stopPicking();
      coordinateOpen.value = false;
    }
  },
);

watch([zoom, width, showGuides], () => {
  fallbackSize.value = undefined;
});

watch(
  scrollArea,
  (element, _, onCleanup) => {
    if (!element) return;
    let resizeTimer = 0;
    const resize = new ResizeObserver(([entry]) => {
      const nextWidth = entry?.contentRect.width ?? 0;
      if (resizeTimer) {
        window.clearTimeout(resizeTimer);
        resizeTimer = 0;
      }
      if (width.value === 0 || nextWidth === 0) {
        width.value = nextWidth;
        return;
      }
      const remaining = railTransitionUntil - performance.now();
      const delay = remaining > 0 ? remaining : 80;
      resizeTimer = window.setTimeout(() => {
        resizeTimer = 0;
        width.value = nextWidth;
      }, delay);
    });
    resize.observe(element);

    const visibility = new IntersectionObserver(([entry]) => {
      containerVisible.value = entry?.isIntersecting ?? false;
    });
    visibility.observe(element);

    const observer = new IntersectionObserver(
      (entries) => {
        let changed = false;
        const next = new Set(visiblePages.value);
        for (const entry of entries) {
          const raw = (entry.target as HTMLElement).dataset.pageNumber;
          const pageNum = Number(raw);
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
        if (changed) visiblePages.value = next;
      },
      { root: element, rootMargin: "800px 0px" },
    );
    renderObserver = observer;
    for (const slot of pageSlots.values()) {
      observer.observe(slot);
    }

    const handleScroll = () => {
      if (scrollRaf) return;
      scrollRaf = window.requestAnimationFrame(() => {
        scrollRaf = 0;
        syncActivePageFromScroll();
      });
    };
    element.addEventListener("scroll", handleScroll, { passive: true });

    let wheelDelta = 0;
    const handleWheel = (event: WheelEvent) => {
      if (!event.ctrlKey && !event.metaKey) return;
      event.preventDefault();
      if (event.deltaY === 0) return;
      const delta = normalizeWheelDeltaY(event.deltaY, event.deltaMode);
      if (wheelDelta !== 0 && Math.sign(wheelDelta) !== Math.sign(delta)) {
        wheelDelta = 0;
      }
      wheelDelta += delta;
      if (Math.abs(wheelDelta) < WHEEL_ZOOM_THRESHOLD) return;
      const direction = wheelDelta < 0 ? 1 : -1;
      wheelDelta = 0;
      zoom.value = stepZoom(zoom.value, direction);
    };
    element.addEventListener("wheel", handleWheel, { passive: false });

    onCleanup(() => {
      if (resizeTimer) {
        window.clearTimeout(resizeTimer);
        resizeTimer = 0;
      }
      resize.disconnect();
      visibility.disconnect();
      observer.disconnect();
      if (renderObserver === observer) renderObserver = undefined;
      element.removeEventListener("scroll", handleScroll);
      element.removeEventListener("wheel", handleWheel);
      if (scrollRaf) {
        window.cancelAnimationFrame(scrollRaf);
        scrollRaf = 0;
      }
    });
  },
  { flush: "post" },
);

watch(
  () => props.snapshotKey,
  (snapshotKey, _, onCleanup) => {
    pdfDocument.value = undefined;
    loadError.value = "";
    xfaFallback.value = false;
    hasAcroForm.value = false;
    hasXfa.value = false;
    pdfVersion.value = "";
    visiblePages.value = new Set();
    pageStates.value = new Map();
    fallbackSize.value = undefined;
    stopPicking();
    coordinateOpen.value = false;
    const bytes = props.bytes;
    let cancelled = false;
    let task: LoadingTask | undefined;
    onCleanup(() => {
      cancelled = true;
      if (task) destroying = task.destroy().catch(() => undefined);
    });

    void (async () => {
      try {
        await destroying;
        const pdf = await loadPdfModule();
        if (cancelled) return;
        task = loadDocument(pdf, bytes);
        let fallback = false;
        let xfaError: unknown;
        let loaded = await task.promise.catch((error: unknown) => {
          if (!(error instanceof Error) || error.name !== "UnknownErrorException") throw error;
          xfaError = error;
          return undefined;
        });
        if (cancelled) return;
        if (!loaded || (loaded.isPureXfa && loaded.numPages === 0)) {
          // PDF.js can reject an unsupported XFA layout before returning the built-in pages.
          fallback = true;
          if (import.meta.env.DEV) {
            console.warn(
              "[PdfPreview] XFA layout fallback to built-in pages",
              xfaError ?? "PDF.js produced 0 XFA pages",
            );
          }
          destroying = task.destroy().catch(() => undefined);
          task = undefined;
          await destroying;
          if (cancelled) return;
          task = loadDocument(pdf, bytes, false);
          loaded = await task.promise;
        }
        if (!cancelled) {
          xfaFallback.value = fallback;
          pdfDocument.value = loaded;
          void loaded
            .getMetadata()
            .then((meta) => {
              if (cancelled) return;
              hasAcroForm.value = Boolean(meta?.info?.IsAcroFormPresent);
              hasXfa.value = Boolean(meta?.info?.IsXFAPresent);
              pdfVersion.value =
                typeof meta?.info?.PDFFormatVersion === "string"
                  ? meta.info.PDFFormatVersion.trim()
                  : "";
              if (
                import.meta.env.DEV &&
                !loaded.isPureXfa &&
                !fallback &&
                meta?.info?.IsXFAPresent
              ) {
                console.info("[PdfPreview] XFA document rendered as built-in pages", {
                  isAcroFormPresent: Boolean(meta.info.IsAcroFormPresent),
                  isPureXfa: loaded.isPureXfa,
                });
              }
            })
            .catch(() => undefined);
          emit("loaded", snapshotKey, loaded.numPages, loaded.isPureXfa);
          if (props.pageNumber > 1) {
            void nextTick(() => scrollToPage(props.pageNumber));
          }
        }
      } catch (error) {
        if (!cancelled) {
          if (import.meta.env.DEV) console.error("[PdfPreview] load failed", error);
          loadError.value = "PDF 加载失败。请检查文件完整性或同源预览资源。";
        }
      }
    })();
  },
  { immediate: true },
);

watch(
  () => props.pageNumber,
  (nextPage) => {
    if (nextPage === lastEmittedPage) {
      lastEmittedPage = undefined;
      return;
    }
    void nextTick(() => scrollToPage(nextPage));
  },
);

onBeforeUnmount(() => {
  if (scrollRaf) {
    window.cancelAnimationFrame(scrollRaf);
    scrollRaf = 0;
  }
  renderObserver?.disconnect();
  pageSlots.clear();
});

const resolvedPageCount = computed(() => pdfDocument.value?.numPages ?? props.pageCount ?? 0);
const pdfTypeNotice = computed<{
  tone: InfoNoticeTone;
  title: string;
  description: string;
} | null>(() => {
  const doc = pdfDocument.value;
  if (!doc || loadError.value) return null;
  const versionSuffix = pdfVersion.value ? ` · PDF ${pdfVersion.value}` : "";
  if (doc.isPureXfa) {
    return {
      tone: "info",
      title: `动态 XFA 表单${versionSuffix}`,
      description: "由 XFA 模板与数据动态生成页面（只读预览）。",
    };
  }
  if (xfaFallback.value) {
    return {
      tone: "warn",
      title: `动态 XFA 表单（已降级）${versionSuffix}`,
      description: "动态版式无法渲染，当前显示 PDF 内置页面（只读）。",
    };
  }
  if (
    props.pdfFormat === "HYBRID_XFA" ||
    (props.pdfFormat === "XFA" && hasAcroForm.value) ||
    (!props.pdfFormat && hasXfa.value && hasAcroForm.value)
  ) {
    return {
      tone: "neutral",
      title: `混合 XFA 表单${versionSuffix}`,
      description: "同时包含 XFA 数据流与 AcroForm 控件，当前显示 PDF 内置页面（只读）。",
    };
  }
  if (props.pdfFormat === "XFA" || (!props.pdfFormat && hasXfa.value)) {
    return {
      tone: "neutral",
      title: `静态 XFA 表单${versionSuffix}`,
      description: "未启用动态版式，当前显示 PDF 内置页面（只读）。",
    };
  }
  if (props.pdfFormat === "ACROFORM" || (!props.pdfFormat && hasAcroForm.value)) {
    if (props.hasSignature) {
      return {
        tone: "warn",
        title: `AcroForm 表单（含数字签名）${versionSuffix}`,
        description: "检测到数字签名，表单字段为只读。",
      };
    }
    if (!props.inspected) {
      return {
        tone: "neutral",
        title: `AcroForm 表单（本地预览）${versionSuffix}`,
        description: "检测到 AcroForm 表单控件，解析后可查看与编辑字段。",
      };
    }
    if (props.editable) {
      return {
        tone: "info",
        title: `AcroForm 表单${versionSuffix}`,
        description: "标准交互式表单 PDF，支持字段编辑与签章。",
      };
    }
    return {
      tone: "neutral",
      title: `AcroForm 表单（只读）${versionSuffix}`,
      description: "包含 AcroForm 表单字段，当前文档为只读状态。",
    };
  }
  if (props.hasSignature) {
    return {
      tone: "warn",
      title: `普通 PDF（含数字签名）${versionSuffix}`,
      description: "无表单字段，文档包含数字签名，支持验签与内容流查看。",
    };
  }
  if (!props.inspected) {
    return {
      tone: "neutral",
      title: `普通 PDF（本地预览）${versionSuffix}`,
      description: "仅在浏览器本地渲染，尚未解析服务端结构与签章信息。",
    };
  }
  return {
    tone: "neutral",
    title: `普通 PDF${versionSuffix}`,
    description: "标准文档页面（无表单字段），支持预览、内容流排查与签章。",
  };
});
const pageNumbers = computed(() =>
  Array.from({ length: resolvedPageCount.value }, (_, index) => index + 1),
);

const markersByPage = computed(() => {
  const map = new Map<number, PageMarker[]>();
  for (const marker of props.markers ?? []) {
    const pageNum = (marker.pageIndex ?? props.pageNumber - 1) + 1;
    const list = map.get(pageNum);
    if (list) list.push(marker);
    else map.set(pageNum, [marker]);
  }
  return map;
});

const streamEventsByPage = computed(() => {
  const map = new Map<number, readonly StreamEvent[]>();
  for (const item of props.streamPages ?? []) {
    map.set(item.pageNumber, item.events);
  }
  return map;
});

const activePageState = computed(() => pageStates.value.get(props.pageNumber));
const activeViewport = computed(() => activePageState.value?.viewport);
const activePageReady = computed(() => activePageState.value?.ready === true);
const pagePlacement = computed(() =>
  props.placement?.pageIndex === props.pageNumber - 1 ? props.placement : undefined,
);

function setPageSlot(pageNumber: number, el: Element | ComponentPublicInstance | null) {
  const previous = pageSlots.get(pageNumber);
  if (previous && previous !== el) {
    renderObserver?.unobserve(previous);
    pageSlots.delete(pageNumber);
  }
  if (el instanceof HTMLElement) {
    pageSlots.set(pageNumber, el);
    renderObserver?.observe(el);
  }
}

function isPageVisible(pageNumber: number) {
  if (!containerVisible.value) return false;
  if (visiblePages.value.has(pageNumber)) return true;
  // 始终保留当前页及其紧邻前后页处于可渲染状态，避免切页或初次加载时白屏。
  return Math.abs(pageNumber - props.pageNumber) <= 1;
}

function scrollToPage(targetPage: number) {
  const container = scrollArea.value;
  const slot = pageSlots.get(targetPage);
  if (!container || !slot) return;
  const top = Math.max(0, slot.offsetTop - 14);
  suppressScrollSyncUntil = performance.now() + 140;
  container.scrollTo({ top, behavior: "instant" });
}

function syncActivePageFromScroll() {
  const container = scrollArea.value;
  if (!container || pageSlots.size === 0) return;
  if (performance.now() < suppressScrollSyncUntil) return;

  const containerRect = container.getBoundingClientRect();
  let bestPage = props.pageNumber;
  let bestVisibleHeight = -1;

  for (const [pageNumber, slot] of pageSlots.entries()) {
    const rect = slot.getBoundingClientRect();
    const visibleTop = Math.max(rect.top, containerRect.top);
    const visibleBottom = Math.min(rect.bottom, containerRect.bottom);
    const visibleHeight = Math.max(0, visibleBottom - visibleTop);
    if (visibleHeight > bestVisibleHeight) {
      bestVisibleHeight = visibleHeight;
      bestPage = pageNumber;
    }
  }

  if (bestVisibleHeight > 0 && bestPage !== props.pageNumber) {
    lastEmittedPage = bestPage;
    emit("page", bestPage);
  }
}

function jumpToPage(targetPage: number) {
  if (targetPage < 1 || targetPage > resolvedPageCount.value) return;
  if (targetPage === props.pageNumber) {
    scrollToPage(targetPage);
    return;
  }
  lastEmittedPage = undefined;
  emit("page", targetPage);
}

function toggleThumbnails() {
  thumbnailsOpen.value = !thumbnailsOpen.value;
  if (
    typeof window !== "undefined" &&
    window.matchMedia("(min-width: 961px)").matches &&
    !window.matchMedia("(prefers-reduced-motion: reduce)").matches
  ) {
    railTransitionUntil = performance.now() + 290;
  }
}

function handleSelectThumbnail(targetPage: number) {
  jumpToPage(targetPage);
  if (typeof window !== "undefined" && window.matchMedia("(max-width: 960px)").matches) {
    thumbnailsOpen.value = false;
  }
}

function commitPageInput(input: HTMLInputElement) {
  const value = input.valueAsNumber;
  if (Number.isInteger(value) && value >= 1 && value <= resolvedPageCount.value) {
    jumpToPage(value);
  } else {
    input.value = String(props.pageNumber);
  }
}

function handlePageViewport(payload: {
  pageNumber: number;
  viewport: Viewport | undefined;
  ready: boolean;
}) {
  pageStates.value.set(payload.pageNumber, {
    viewport: payload.viewport,
    ready: payload.ready,
  });
  triggerRef(pageStates);
  if (payload.viewport && (!fallbackSize.value || payload.pageNumber === 1)) {
    fallbackSize.value = {
      width: payload.viewport.width,
      height: payload.viewport.height,
    };
  }
}

function toggleGuides() {
  showGuides.value = !showGuides.value;
  if (!showGuides.value) pinGuidesEnabled.value = false;
}

function stopPicking() {
  picking.value = false;
  firstCorner.value = undefined;
}

function togglePicking() {
  if (picking.value) stopPicking();
  else picking.value = true;
}

function acceptPlacement(
  pageNumber: number,
  view: Viewport,
  x1: number,
  y1: number,
  x2: number,
  y2: number,
) {
  const [minX, minY, maxX, maxY] = view.viewBox;
  const left = Math.min(x1, x2);
  const bottom = Math.min(y1, y2);
  const right = Math.max(x1, x2);
  const top = Math.max(y1, y2);
  if (
    ![left, bottom, right, top].every(Number.isFinite) ||
    left < minX ||
    bottom < minY ||
    right > maxX ||
    top > maxY ||
    left >= right ||
    bottom >= top
  ) {
    toast.error("请选择同一页内两个不同的对角点。");
    return false;
  }
  emit("placement", {
    pageIndex: pageNumber - 1,
    rect: [left, bottom, right, top],
  });
  stopPicking();
  return true;
}

function handlePickCorner(payload: {
  pageNumber: number;
  viewport: Viewport;
  x: number;
  y: number;
}) {
  const current = firstCorner.value;
  if (!current || current.pageNumber !== payload.pageNumber) {
    firstCorner.value = {
      pageNumber: payload.pageNumber,
      coords: [payload.x, payload.y],
    };
    if (payload.pageNumber !== props.pageNumber) {
      lastEmittedPage = payload.pageNumber;
      emit("page", payload.pageNumber);
    }
    return;
  }
  if (
    acceptPlacement(
      payload.pageNumber,
      payload.viewport,
      current.coords[0],
      current.coords[1],
      payload.x,
      payload.y,
    )
  ) {
    placementToggle.value?.focus();
  }
}

function handleOpenCoordinateForm(pageNumber: number) {
  if (pageNumber !== props.pageNumber) {
    lastEmittedPage = pageNumber;
    emit("page", pageNumber);
  }
  coordinateOpen.value = true;
  void nextTick(() => {
    coordinateForm.value?.querySelector("input")?.focus();
  });
}

function enterCoordinates(event: SubmitEvent) {
  const view = activeViewport.value;
  if (!view || !activePageReady.value || !(event.currentTarget instanceof HTMLFormElement)) return;
  const fields = new FormData(event.currentTarget);
  const coordinate = (index: number) => {
    const value = fields.get(String(index));
    return typeof value === "string" && value !== "" ? Number(value) : NaN;
  };
  acceptPlacement(
    props.pageNumber,
    view,
    coordinate(0),
    coordinate(1),
    coordinate(2),
    coordinate(3),
  );
}

function updateZoom(value: unknown) {
  const parsed = Number(value);
  if (Number.isFinite(parsed) && parsed > 0) zoom.value = clampZoom(parsed);
}
</script>

<template>
  <section class="flex h-full min-h-0 min-w-0 flex-col bg-background" aria-label="PDF 预览">
    <div
      v-if="placementEnabled"
      class="shrink-0 grid gap-2 border-b border-foreground/[0.06] bg-secondary px-4 py-2.5"
    >
      <div class="flex flex-wrap items-center gap-2">
        <button
          ref="placementToggle"
          type="button"
          :aria-pressed="picking"
          :disabled="!pdfDocument || Boolean(loadError)"
          class="inline-flex min-h-8 items-center gap-1.5 rounded-sm border px-3 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,border-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-45 active:scale-[0.96] motion-reduce:active:scale-100"
          :class="
            picking
              ? 'border-primary bg-primary text-primary-foreground hover:bg-primary-focus'
              : 'border-input bg-card text-foreground hover:bg-muted hover:border-foreground/25'
          "
          @click="togglePicking"
        >
          <Crosshair class="size-3.5" />
          在预览中选择章位
        </button>
        <Button
          v-if="placement"
          type="button"
          variant="ghost"
          size="sm"
          @click="
            stopPicking();
            emit('placement', undefined);
          "
        >
          <X class="size-3.5" />
          清除章位
        </Button>
        <div class="text-[12px] text-muted-foreground" role="status">
          <template v-if="placement">
            章位在第 {{ placement.pageIndex + 1 }} 页 · PDF 坐标
            <span class="inline-block tabular-nums">
              左下角 ({{ placement.rect[0].toFixed(2) }}, {{ placement.rect[1].toFixed(2) }})
            </span>
            <span class="inline-block tabular-nums">
              右上角 ({{ placement.rect[2].toFixed(2) }}, {{ placement.rect[3].toFixed(2) }})
            </span>
          </template>
        </div>
      </div>

      <p v-if="picking" class="text-[12px] text-primary" role="status">
        <template v-if="firstCorner">
          已在第 {{ firstCorner.pageNumber }} 页选取首个角点（PDF 坐标 X
          {{ firstCorner.coords[0].toFixed(2) }}，Y {{ firstCorner.coords[1].toFixed(2) }}）。
          请选择同页的另一个角。
        </template>
        <template v-else>请在目标页面选择矩形的第一个角。</template>
      </p>

      <Collapsible v-if="activeViewport" :key="pageNumber" v-model:open="coordinateOpen">
        <CollapsibleTrigger as-child>
          <button
            type="button"
            class="group inline-flex items-center gap-1 rounded-[5px] text-[12px] text-primary transition-colors duration-150 hover:text-primary-focus focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
          >
            <ChevronRight
              class="size-3.5 transition-transform duration-200 group-data-[state=open]:rotate-90 motion-reduce:transition-none"
            />
            输入第 {{ pageNumber }} 页的 PDF 坐标
          </button>
        </CollapsibleTrigger>
        <CollapsibleContent>
          <form
            ref="coordinateForm"
            class="mt-2.5 flex flex-wrap items-end gap-2.5 pt-0.5"
            @submit.prevent="enterCoordinates"
          >
            <label
              v-for="(label, index) in coordinateLabels"
              :key="label"
              class="grid gap-1 text-[12px] text-muted-foreground"
            >
              {{ label }}
              <input
                :name="String(index)"
                type="number"
                step="any"
                required
                :value="pagePlacement?.rect[index]"
                class="h-8 w-24 rounded-sm border border-input bg-card px-2.5 text-[12px] tabular-nums text-foreground transition-[border-color] duration-150 focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring"
              />
            </label>
            <Button type="submit" size="sm" variant="default" :disabled="!activePageReady">
              应用章位
            </Button>
          </form>
        </CollapsibleContent>
      </Collapsible>
    </div>

    <InfoNotice
      v-if="pdfTypeNotice"
      variant="banner"
      :tone="pdfTypeNotice.tone"
      :title="pdfTypeNotice.title"
      :description="pdfTypeNotice.description"
    />

    <div class="preview-body relative flex min-h-0 min-w-0 flex-1 overflow-hidden">
      <PdfThumbnailRail
        :pdf-document="pdfDocument"
        :page-count="resolvedPageCount"
        :active-page="pageNumber"
        :open="thumbnailsOpen"
        @select="handleSelectThumbnail"
        @toggle="toggleThumbnails"
        @close="thumbnailsOpen = false"
      />

      <div class="preview-stage relative flex min-h-0 min-w-0 flex-1 flex-col">
        <div
          ref="scrollArea"
          class="preview-area bg-background focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring"
          tabindex="0"
          aria-label="可滚动的 PDF 页面"
        >
          <p v-if="loadError" class="m-2 text-[14px] text-muted-foreground" role="status">
            {{ loadError }}
          </p>
          <div
            v-else-if="!pdfDocument"
            class="flex flex-col items-center gap-4 px-2 py-4"
            role="status"
            aria-label="正在加载 PDF"
          >
            <div
              class="apple-product-shadow flex aspect-[1/1.414] w-full max-w-[680px] flex-col justify-between rounded-[2px] bg-card p-8 ring-1 ring-foreground/[0.06] sm:p-10"
              aria-hidden="true"
            >
              <div class="space-y-6">
                <div class="space-y-2.5">
                  <div class="h-6 w-2/5 rounded bg-foreground/[0.08] motion-safe:animate-pulse" />
                  <div class="h-3.5 w-1/4 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                </div>
                <div class="h-px w-full bg-foreground/[0.06]" />
                <div class="space-y-2.5">
                  <div class="h-3 w-full rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                  <div class="h-3 w-[94%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                  <div class="h-3 w-[86%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                  <div class="h-3 w-[68%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                </div>
                <div class="grid grid-cols-3 gap-3 pt-2">
                  <div class="h-16 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                  <div class="h-16 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                  <div class="h-16 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                </div>
                <div class="space-y-2.5 pt-2">
                  <div class="h-3 w-[92%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                  <div class="h-3 w-full rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                  <div class="h-3 w-[78%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                </div>
              </div>
              <div class="flex items-center justify-between pt-6">
                <div class="h-2.5 w-20 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
                <div class="h-2.5 w-12 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
              </div>
            </div>
            <span class="text-[12px] text-muted-foreground">正在加载 PDF…</span>
          </div>
          <div v-else class="preview-pages">
            <div
              v-for="num in pageNumbers"
              :key="num"
              :ref="(el) => setPageSlot(num, el)"
              :data-page-number="num"
              class="preview-page-slot"
            >
              <div
                v-if="resolvedPageCount > 1"
                class="mb-2 text-center text-[11px] font-normal tabular-nums tracking-[-0.01em] text-muted-foreground"
                aria-hidden="true"
              >
                第 {{ num }} / {{ resolvedPageCount }} 页
              </div>
              <PdfPageView
                :pdf-document="pdfDocument"
                :page-number="num"
                :zoom="zoom"
                :available-width="width"
                :visible="isPageVisible(num)"
                :fallback-size="fallbackSize"
                :show-guides="showGuides"
                :pin-guides-enabled="pinGuidesEnabled"
                :markers="markersByPage.get(num) ?? []"
                :active-field="activeField"
                :placement="placement?.pageIndex === num - 1 ? placement : undefined"
                :picking="picking"
                :first-corner="firstCorner?.pageNumber === num ? firstCorner.coords : undefined"
                :stream-highlight="
                  streamHighlight?.pageNumber === num ? streamHighlight : undefined
                "
                :stream-hover="streamHover?.pageNumber === num ? streamHover : undefined"
                :stream-events="streamEventsByPage.get(num)"
                :stream-sync-enabled="streamSyncEnabled"
                :stream-scroll-token="streamHighlight?.pageNumber === num ? streamScrollToken : 0"
                :stream-flash-token="streamHighlight?.pageNumber === num ? streamFlashToken : 0"
                :xfa-target="xfaTarget?.pageNumber === num ? xfaTarget : undefined"
                @viewport="handlePageViewport"
                @field="emit('field', $event)"
                @pick-corner="handlePickCorner"
                @open-coordinate-form="handleOpenCoordinateForm"
                @cancel-picking="
                  stopPicking();
                  placementToggle?.focus();
                "
                @stream-hover="emit('stream-hover', $event)"
                @stream-select="emit('stream-select', $event)"
                @xfa-select="emit('xfa-select', $event)"
              />
            </div>
          </div>
        </div>

        <div
          class="canvas-dock-wrap pointer-events-none absolute inset-x-4 bottom-4 z-20 flex justify-end"
        >
          <div
            role="toolbar"
            aria-label="PDF 画布控制栏"
            class="canvas-dock apple-frosted-white apple-overlay-shadow pointer-events-auto inline-flex max-w-full flex-wrap items-center justify-end gap-1 rounded-[14px] border border-foreground/[0.08] p-1.5"
          >
            <div class="flex items-center gap-0.5">
              <button
                type="button"
                aria-label="上一页"
                title="上一页"
                :disabled="pageNumber <= 1 || resolvedPageCount <= 0"
                class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
                @click="jumpToPage(pageNumber - 1)"
              >
                <ChevronLeft class="size-3.5" />
              </button>
              <label
                class="flex items-center gap-1 px-0.5 text-[12px] tabular-nums text-muted-foreground"
              >
                <span class="sr-only">页码</span>
                <input
                  type="number"
                  min="1"
                  :max="Math.max(1, resolvedPageCount)"
                  :value="pageNumber"
                  :disabled="resolvedPageCount <= 0"
                  class="dock-page-input h-7 w-11 rounded-[6px] border border-foreground/[0.08] bg-card/90 px-1.5 text-center text-[12px] tabular-nums text-foreground transition-[border-color] duration-150 focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring disabled:opacity-45"
                  @change="commitPageInput($event.target as HTMLInputElement)"
                  @keydown.enter.prevent="commitPageInput($event.target as HTMLInputElement)"
                />
                <span aria-hidden="true"
                  >/ {{ resolvedPageCount > 0 ? resolvedPageCount : "—" }}</span
                >
              </label>
              <button
                type="button"
                aria-label="下一页"
                title="下一页"
                :disabled="resolvedPageCount <= 0 || pageNumber >= resolvedPageCount"
                class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
                @click="jumpToPage(pageNumber + 1)"
              >
                <ChevronRight class="size-3.5" />
              </button>
            </div>

            <span class="mx-0.5 h-4 w-px shrink-0 bg-foreground/[0.08]" aria-hidden="true"></span>

            <div class="flex items-center gap-1">
              <button
                type="button"
                :aria-pressed="showGuides"
                aria-label="坐标线"
                title="显示/隐藏坐标线"
                class="inline-flex h-7 items-center gap-1 rounded-[8px] px-2 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring active:scale-[0.96] motion-reduce:active:scale-100"
                :class="
                  showGuides
                    ? 'bg-primary text-primary-foreground hover:bg-primary-focus'
                    : 'text-foreground hover:bg-foreground/[0.05]'
                "
                @click="toggleGuides"
              >
                <Ruler class="size-3.5 shrink-0" />
                <span class="dock-label">坐标线</span>
              </button>
              <button
                type="button"
                :aria-pressed="pinGuidesEnabled"
                :disabled="!showGuides"
                aria-label="右击固定"
                title="在 PDF 页面右击固定坐标线，再右击解除"
                class="inline-flex h-7 items-center gap-1 rounded-[8px] px-2 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.96] motion-reduce:active:scale-100"
                :class="
                  pinGuidesEnabled
                    ? 'bg-primary text-primary-foreground hover:bg-primary-focus'
                    : 'text-foreground hover:bg-foreground/[0.05]'
                "
                @click="pinGuidesEnabled = !pinGuidesEnabled"
              >
                <Pin class="size-3.5 shrink-0" />
                <span class="dock-label">右击固定</span>
              </button>
            </div>

            <span class="mx-0.5 h-4 w-px shrink-0 bg-foreground/[0.08]" aria-hidden="true"></span>

            <div class="flex items-center gap-0.5">
              <button
                type="button"
                aria-label="缩小"
                title="缩小"
                :disabled="zoom <= MIN_ZOOM"
                class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
                @click="zoom = stepZoom(zoom, -1)"
              >
                <Minus class="size-3.5" />
              </button>
              <Select :model-value="String(zoom)" @update:model-value="updateZoom">
                <SelectTrigger
                  class="min-h-7 h-7 w-[92px] border-transparent bg-transparent px-2 py-0.5 text-[12px] tabular-nums hover:border-transparent hover:bg-foreground/[0.05]"
                  aria-label="缩放比例"
                >
                  <SelectValue>{{ formatZoomLabel(zoom) }}</SelectValue>
                </SelectTrigger>
                <SelectContent side="top" align="end">
                  <SelectItem value="0.5">50%</SelectItem>
                  <SelectItem value="0.75">75%</SelectItem>
                  <SelectItem value="1">适合宽度</SelectItem>
                  <SelectItem value="1.25">125%</SelectItem>
                  <SelectItem value="1.5">150%</SelectItem>
                  <SelectItem value="2">200%</SelectItem>
                  <SelectItem value="3">300%</SelectItem>
                </SelectContent>
              </Select>
              <button
                type="button"
                aria-label="放大"
                title="放大"
                :disabled="zoom >= MAX_ZOOM"
                class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
                @click="zoom = stepZoom(zoom, 1)"
              >
                <Plus class="size-3.5" />
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.preview-stage {
  container-type: inline-size;
}
.preview-area {
  position: relative;
  flex: 1 1 0%;
  min-height: 0;
  overflow: auto;
  overscroll-behavior: contain;
  padding: 24px 20px 84px;
}
.preview-pages {
  display: flex;
  flex-direction: column;
  gap: 28px;
  min-width: max-content;
}
.preview-page-slot {
  width: max-content;
  margin-inline: auto;
}
.dock-page-input {
  -moz-appearance: textfield;
}
.dock-page-input::-webkit-inner-spin-button,
.dock-page-input::-webkit-outer-spin-button {
  -webkit-appearance: none;
  margin: 0;
}
@container (max-width: 560px) {
  .dock-label {
    display: none;
  }
}
@media (max-width: 960px) {
  .preview-body {
    flex: none;
    min-height: 22rem;
    height: 62dvh;
  }
}
</style>
