<script setup lang="ts">
import { ChevronDown, Copy, Download, Layers, RotateCcw } from "@lucide/vue";
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  provide,
  ref,
  shallowRef,
  toRef,
  triggerRef,
  useTemplateRef,
  watch,
} from "vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import { formatBytes } from "@/lib/format";
import type { Viewport } from "@/lib/pdfjs";
import type {
  InspectResult,
  PageGeometry,
  PageOperateRequest,
  PdfFormat,
  PdfRevisionLayer,
  PdfVersionInfo,
  SignaturePlacement,
  SignatureRegionInfo,
  StreamEvent,
  StreamHighlight,
  StreamPage,
  XRayOptions,
} from "../api";
import type { TextEditing } from "../edit/useTextEditing";
import { extractTextBlocks } from "../edit/textBlocks";
import type { XfaPageField } from "../xfaLocate";
import PdfControlProbePanel from "./PdfControlProbePanel.vue";
import PdfDocumentInfoDrawer from "./PdfDocumentInfoDrawer.vue";
import PdfPageView from "./PdfPageView.vue";
import PdfThumbnailRail from "./PdfThumbnailRail.vue";
import PlacementPanel from "./PlacementPanel.vue";
import PreviewCanvasDock from "./PreviewCanvasDock.vue";
import PreviewLoadingSkeleton from "./PreviewLoadingSkeleton.vue";
import { type PageMarker } from "./pdfCoords";
import { resolvePdfTypeNotice } from "./pdfTypeNotice";
import {
  type DocumentSlideState,
  type InspectedControl,
  PREVIEW_OVERLAY_KEY,
} from "./previewContext";
import { usePdfDocument } from "./usePdfDocument";
import { usePlacementPicker } from "./usePlacementPicker";
import { usePreviewViewport } from "./usePreviewViewport";
import { DEFAULT_PAGE_ASPECT_RATIO } from "./previewPageGeometry";

interface PageRenderState {
  viewport: Viewport | undefined;
  ready: boolean;
}

const props = defineProps<{
  bytes: Uint8Array;
  snapshotKey: string;
  filename?: string;
  pageNumber: number;
  pageCount?: number;
  pdfFormat?: PdfFormat;
  versionInfo?: PdfVersionInfo | null;
  inspectedResult?: InspectResult | null;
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
  streamLoading?: boolean;
  streamSyncEnabled?: boolean;
  streamScrollToken?: number;
  streamFlashToken?: number;
  xfaTarget?: XfaPageField & { token: number };
  textEdit: TextEditing;
  activeRevisionLayer?: PdfRevisionLayer;
  ocgVisibility?: ReadonlyMap<string, boolean>;
  pageSurgeryEnabled?: boolean;
  busy?: boolean;
}>();

const emit = defineEmits<{
  page: [number];
  field: [string];
  placement: [SignaturePlacement | undefined];
  loaded: [snapshotKey: string, pageCount: number, dynamicXfa: boolean];
  "stream-hover": [(StreamHighlight & { eventIndex: number }) | undefined];
  "stream-select": [StreamHighlight & { eventIndex: number }];
  "xfa-select": [payload: { pageNumber: number; elementId: string; name: string; somPath: string }];
  "exit-revision-preview": [];
  "download-revision": [layer: PdfRevisionLayer];
  "copy-revision-base64": [layer: PdfRevisionLayer];
  "xray-need-stream": [];
  "operate-pages": [request: PageOperateRequest];
  "open-crop": [selectedPages: number[]];
  "open-merge": [];
}>();

const scrollArea = useTemplateRef<HTMLElement>("scrollArea");
const pagesArea = useTemplateRef<HTMLElement>("pagesArea");
const previewDock = useTemplateRef<InstanceType<typeof PreviewCanvasDock>>("previewDock");
const placementPanel = useTemplateRef<InstanceType<typeof PlacementPanel>>("placementPanel");
const placementPanelLayer = useTemplateRef<HTMLElement>("placementPanelLayer");
const dockHeight = ref(40);

const showGuides = ref(window.matchMedia("(min-width: 640px)").matches);
const pinGuidesEnabled = ref(false);
const xray = ref<XRayOptions>({
  boxes: false,
  fields: false,
  textRuns: false,
  hotspots: false,
});
const inspectedControl = ref<InspectedControl>();
const probeCrosshair = ref(true);
const probeDiagonal = ref(true);

watch(
  () => xray.value.textRuns,
  (enabled) => {
    if (!enabled) inspectedControl.value = undefined;
  },
);
watch(
  () => props.snapshotKey,
  () => {
    inspectedControl.value = undefined;
  },
);
const infoDrawerOpen = ref(false);
const desktopLayout = window.matchMedia("(min-width: 961px)");
const thumbnailsOpen = ref(desktopLayout.matches);
const pageStates = shallowRef(new Map<number, PageRenderState>());
const fallbackAspectRatio = ref(DEFAULT_PAGE_ASPECT_RATIO);
const hasMeasuredAspect = ref(false);

const resolvedPageCount = computed(() => pdfDocument.value?.numPages ?? props.pageCount ?? 0);

const {
  width,
  zoom,
  stageInsetOpen,
  railAnimating,
  railClipX,
  setPageSlot,
  isPageVisible,
  scrollToPage,
  jumpToPage,
  emitPickedPage,
  syncRailLayout,
  resetScrollState,
} = usePreviewViewport({
  scrollArea,
  pagesArea,
  pageNumber: toRef(props, "pageNumber"),
  resolvedPageCount,
  showGuides,
  initialRailOpen: thumbnailsOpen.value,
  getPageAspectRatio: (page) => {
    const viewport = pageStates.value.get(page)?.viewport;
    return viewport ? viewport.height / viewport.width : fallbackAspectRatio.value;
  },
  onPageEmit: (nextPage) => emit("page", nextPage),
});

const activePageState = computed(() => pageStates.value.get(props.pageNumber));
const activeViewport = computed(() => activePageState.value?.viewport);
const activePageReady = computed(() => activePageState.value?.ready === true);
const pagePlacement = computed(() =>
  props.placement?.pageIndex === props.pageNumber - 1 ? props.placement : undefined,
);
const placementPageSize = computed(() => {
  const targetPage = (props.placement?.pageIndex ?? props.pageNumber - 1) + 1;
  const crop = pageGeometriesByPage.value.get(targetPage)?.cropBox;
  if (crop && crop.length >= 4) {
    return {
      width: Math.abs((crop[2] ?? 0) - (crop[0] ?? 0)),
      height: Math.abs((crop[3] ?? 0) - (crop[1] ?? 0)),
    };
  }
  const viewBox = activeViewport.value?.viewBox;
  if (viewBox && viewBox.length >= 4) {
    return {
      width: Math.abs((viewBox[2] ?? 0) - (viewBox[0] ?? 0)),
      height: Math.abs((viewBox[3] ?? 0) - (viewBox[1] ?? 0)),
    };
  }
  return undefined;
});

const {
  picking,
  firstCorner,
  panelOpen,
  stopPicking,
  resetPicker,
  closePanel,
  togglePanel,
  togglePicking,
  handlePickCorner,
  handleOpenCoordinateForm,
  submitCoordinates,
} = usePlacementPicker({
  placementEnabled: toRef(props, "placementEnabled"),
  pageNumber: toRef(props, "pageNumber"),
  activeViewport,
  activePageReady,
  focusTrigger: () => previewDock.value?.focusPlacementTrigger(),
  focusCoordinateInput: () => placementPanel.value?.focusCoordinateInput(),
  onEmitPlacement: (placement) => emit("placement", placement),
  onSyncPage: emitPickedPage,
});

const placementPanelBottom = computed(() => Math.round(dockHeight.value + 24));

function stripRevisionSuffix(key: string | undefined): string {
  return key ? key.replace(/:rev:\d+$/, "") : "";
}

function parseRevisionOrder(key: string | undefined): number {
  if (!key) return Number.POSITIVE_INFINITY;
  const match = /:rev:(\d+)$/.exec(key);
  return match ? Number(match[1]) : Number.POSITIVE_INFINITY;
}

const documentSlide = shallowRef<DocumentSlideState>({ direction: 0, token: 0 });
let renderedSnapshotKey = props.snapshotKey;

watch(
  () => props.snapshotKey,
  (nextKey) => {
    const prevBase = stripRevisionSuffix(renderedSnapshotKey);
    const nextBase = stripRevisionSuffix(nextKey);
    const sameSource = Boolean(prevBase && nextBase && prevBase === nextBase);

    let direction: -1 | 0 | 1 = 0;
    if (sameSource) {
      const nextOrder = parseRevisionOrder(nextKey);
      const prevOrder = parseRevisionOrder(renderedSnapshotKey);
      if (nextOrder > prevOrder) direction = 1;
      else if (nextOrder < prevOrder) direction = -1;
    }

    if (direction !== 0) {
      documentSlide.value = { direction, token: documentSlide.value.token + 1 };
    } else if (!sameSource) {
      documentSlide.value = { direction: 0, token: documentSlide.value.token };
      renderedSnapshotKey = nextKey;
    }
  },
);

const {
  pdfDocument,
  loadError,
  xfaFallback,
  hasAcroForm,
  hasXfa,
  pdfVersion,
  pdfMetadataInfo,
  locateXfaField,
  locateXfaTemplateField,
} = usePdfDocument({
  bytes: toRef(props, "bytes"),
  snapshotKey: toRef(props, "snapshotKey"),
  onBeforeReset: () => {
    infoDrawerOpen.value = false;
    pageStates.value = new Map();
    fallbackAspectRatio.value = DEFAULT_PAGE_ASPECT_RATIO;
    hasMeasuredAspect.value = false;
    resetScrollState();
    resetPicker();
  },
  onLoaded: (snapshotKey, count, dynamicXfa, sameSource) => {
    renderedSnapshotKey = snapshotKey;
    emit("loaded", snapshotKey, count, dynamicXfa);
    if (sameSource) {
      let hasStale = false;
      for (const pageNum of pageStates.value.keys()) {
        if (pageNum > count) {
          hasStale = true;
          break;
        }
      }
      if (hasStale) {
        const nextStates = new Map<number, PageRenderState>();
        for (const [pageNum, state] of pageStates.value) {
          if (pageNum <= count) nextStates.set(pageNum, state);
        }
        pageStates.value = nextStates;
      }
      return;
    }
    if (props.pageNumber > 1) {
      void nextTick(() => scrollToPage(props.pageNumber));
    }
  },
});

defineExpose({ locateXfaField, locateXfaTemplateField });

watch(
  [() => pdfDocument.value, () => props.snapshotKey, () => props.textEdit.enabled.value],
  ([doc, snapshotKey, enabled], _prev, onCleanup) => {
    if (!doc || !enabled || doc.isPureXfa) {
      props.textEdit.registerDocumentLoader(null);
      return;
    }
    let cancelled = false;
    onCleanup(() => {
      cancelled = true;
      props.textEdit.registerDocumentLoader(null);
    });
    props.textEdit.registerDocumentLoader(async () => {
      for (let pageNum = 1; pageNum <= doc.numPages; pageNum++) {
        if (cancelled || props.snapshotKey !== snapshotKey) return;
        const pageIndex = pageNum - 1;
        if (props.textEdit.blocks.has(pageIndex)) continue;
        const pdfPage = await doc.getPage(pageNum);
        if (cancelled || props.snapshotKey !== snapshotKey) return;
        const content = await pdfPage.getTextContent();
        if (cancelled || props.snapshotKey !== snapshotKey) return;
        props.textEdit.registerBlocks(pageIndex, extractTextBlocks(pageIndex, content.items));
      }
    });
  },
  { immediate: true },
);

provide(PREVIEW_OVERLAY_KEY, {
  activeField: computed(() => props.activeField),
  textEdit: props.textEdit,
  streamHighlight: computed(() => props.streamHighlight),
  streamHover: computed(() => props.streamHover),
  streamSyncEnabled: computed(() => props.streamSyncEnabled),
  streamScrollToken: computed(() => props.streamScrollToken),
  streamFlashToken: computed(() => props.streamFlashToken),
  xfaTarget: computed(() => props.xfaTarget),
  picking,
  firstCorner,
  showGuides,
  pinGuidesEnabled,
  xray,
  inspectedControl,
  probeCrosshair,
  probeDiagonal,
  onInspectControl: (control) => {
    if (control && !xray.value.textRuns) return;
    inspectedControl.value = control;
  },
  ocgVisibility: computed(() => props.ocgVisibility),
  documentSlide,
  onSelectField: (name) => emit("field", name),
  onStreamHover: (event) => emit("stream-hover", event),
  onStreamSelect: (event) => emit("stream-select", event),
  onXfaSelect: (payload) => emit("xfa-select", payload),
  onPickCorner: handlePickCorner,
  onOpenCoordinateForm: handleOpenCoordinateForm,
  onCancelPicking: () => {
    stopPicking();
    previewDock.value?.focusPlacementTrigger();
  },
});

function clearPlacement() {
  stopPicking();
  emit("placement", undefined);
}

function handleDocumentPointerDown(event: PointerEvent) {
  if (!panelOpen.value) return;
  const target = event.target as Element | null;
  if (!target) return;
  if (placementPanelLayer.value?.contains(target)) return;
  if (target.closest("[data-placement-trigger]")) return;
  closePanel();
}

function handleDocumentKeydown(event: KeyboardEvent) {
  if (event.key !== "Escape") return;
  if (panelOpen.value) {
    closePanel();
    previewDock.value?.focusPlacementTrigger();
    return;
  }
  if (picking.value) {
    stopPicking();
    previewDock.value?.focusPlacementTrigger();
  }
}

onMounted(() => {
  desktopLayout.addEventListener("change", syncThumbnailLayout);
  document.addEventListener("pointerdown", handleDocumentPointerDown, true);
  document.addEventListener("keydown", handleDocumentKeydown);
});

onBeforeUnmount(() => {
  desktopLayout.removeEventListener("change", syncThumbnailLayout);
  document.removeEventListener("pointerdown", handleDocumentPointerDown, true);
  document.removeEventListener("keydown", handleDocumentKeydown);
});

const pdfTypeNotice = computed(() =>
  resolvePdfTypeNotice({
    pdfDocument: pdfDocument.value,
    loadError: loadError.value,
    pdfVersion: pdfVersion.value,
    versionInfo: props.versionInfo,
    xfaFallback: xfaFallback.value,
    hasAcroForm: hasAcroForm.value,
    hasXfa: hasXfa.value,
    pdfFormat: props.pdfFormat,
    hasSignature: props.hasSignature,
    inspected: props.inspected,
    editable: props.editable,
  }),
);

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

const pageGeometriesByPage = computed(() => {
  const map = new Map<number, PageGeometry>();
  for (const item of props.inspectedResult?.pages ?? []) {
    map.set(item.pageNumber, item);
  }
  return map;
});

const signatureRegionsByPage = computed(() => {
  const map = new Map<number, SignatureRegionInfo[]>();
  for (const sig of props.inspectedResult?.signatures ?? []) {
    for (const region of sig.regions ?? []) {
      const pageNum = region.pageIndex + 1;
      const list = map.get(pageNum);
      if (list) list.push(region);
      else map.set(pageNum, [region]);
    }
  }
  return map;
});

const xrayMarkersByPage = computed(() => {
  const map = new Map<number, PageMarker[]>();
  for (const field of props.inspectedResult?.fields ?? []) {
    for (const widget of field.widgets ?? []) {
      const pageNum = (widget.pageIndex ?? 0) + 1;
      const marker: PageMarker = {
        name: field.fullName,
        kind: field.kind,
        pageIndex: widget.pageIndex,
        rect: widget.rect,
      };
      const list = map.get(pageNum);
      if (list) list.push(marker);
      else map.set(pageNum, [marker]);
    }
  }
  return map;
});

watch(
  [
    () => xray.value.textRuns || xray.value.hotspots,
    () => props.snapshotKey,
    () => props.streamPages,
  ],
  ([needsStream, , pages]) => {
    if (needsStream && !pages && !props.streamLoading && props.inspected) {
      emit("xray-need-stream");
    }
  },
);

function syncThumbnailLayout() {
  thumbnailsOpen.value = desktopLayout.matches;
  void syncRailLayout(thumbnailsOpen.value, false);
}

function toggleThumbnails() {
  thumbnailsOpen.value = !thumbnailsOpen.value;
  void syncRailLayout(thumbnailsOpen.value, true);
}

function closeThumbnails() {
  thumbnailsOpen.value = false;
  void syncRailLayout(false, false);
}

function handleSelectThumbnail(targetPage: number) {
  jumpToPage(targetPage);
  if (!desktopLayout.matches) closeThumbnails();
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
  if (
    payload.ready &&
    payload.viewport &&
    payload.viewport.width > 0 &&
    (!hasMeasuredAspect.value || payload.pageNumber === 1)
  ) {
    hasMeasuredAspect.value = true;
    fallbackAspectRatio.value = payload.viewport.height / payload.viewport.width;
  }
}

function toggleGuides() {
  showGuides.value = !showGuides.value;
  if (!showGuides.value) pinGuidesEnabled.value = false;
}
</script>

<template>
  <section class="flex h-full min-h-0 min-w-0 flex-col bg-background" aria-label="PDF 预览">
    <InfoNotice
      v-if="pdfTypeNotice"
      variant="banner"
      interactive
      :tone="pdfTypeNotice.tone"
      :title="pdfTypeNotice.title"
      :description="pdfTypeNotice.description"
      :aria-expanded="infoDrawerOpen"
      aria-label="查看 PDF 文档详细信息"
      @click="infoDrawerOpen = !infoDrawerOpen"
    >
      <template #trailing>
        <span class="inline-flex items-center gap-0.5 text-[11px] font-semibold opacity-75">
          <span>详情</span>
          <ChevronDown
            class="size-3.5 transition-transform duration-200 motion-reduce:transition-none"
            :class="{ 'rotate-180': infoDrawerOpen }"
            aria-hidden="true"
          />
        </span>
      </template>
    </InfoNotice>

    <PdfDocumentInfoDrawer
      v-if="pdfTypeNotice"
      v-model:open="infoDrawerOpen"
      :notice="pdfTypeNotice"
      :filename="filename"
      :byte-length="bytes.byteLength"
      :page-count="resolvedPageCount"
      :pdf-version="pdfVersion"
      :version-info="versionInfo"
      :local-metadata="pdfMetadataInfo"
      :inspected="inspectedResult"
    />

    <div
      v-if="activeRevisionLayer"
      class="apple-frosted flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-foreground/[0.06] px-4 py-2 text-[12px]"
      role="status"
    >
      <div class="flex min-w-0 flex-wrap items-center gap-2">
        <Layers class="size-3.5 shrink-0 text-primary" aria-hidden="true" />
        <span class="font-semibold tracking-[-0.01em] text-foreground">
          正在预览修订层 #{{ activeRevisionLayer.revision }} · {{ activeRevisionLayer.label }}
        </span>
        <span class="text-muted-foreground tabular-nums">
          +{{ formatBytes(activeRevisionLayer.deltaBytes) }} · 累计
          {{ formatBytes(activeRevisionLayer.cumulativeBytes) }} ·
          {{ activeRevisionLayer.pageCount }} 页
        </span>
      </div>

      <div class="flex shrink-0 items-center gap-1.5">
        <Button
          type="button"
          variant="outline"
          size="xs"
          @click="emit('download-revision', activeRevisionLayer)"
        >
          <Download class="size-3" />
          下载此层
        </Button>
        <Button
          type="button"
          variant="outline"
          size="xs"
          @click="emit('copy-revision-base64', activeRevisionLayer)"
        >
          <Copy class="size-3" />
          复制 Base64
        </Button>
        <Button type="button" variant="default" size="xs" @click="emit('exit-revision-preview')">
          <RotateCcw class="size-3" />
          返回完整文档
        </Button>
      </div>
    </div>

    <div class="preview-body relative flex min-h-0 min-w-0 flex-1 overflow-hidden">
      <PdfThumbnailRail
        :pdf-document="pdfDocument"
        :page-count="resolvedPageCount"
        :active-page="pageNumber"
        :open="thumbnailsOpen"
        :defer-render="railAnimating"
        :surgery-enabled="pageSurgeryEnabled"
        :busy="busy"
        @select="handleSelectThumbnail"
        @toggle="toggleThumbnails"
        @close="closeThumbnails"
        @operate-pages="emit('operate-pages', $event)"
        @open-crop="emit('open-crop', $event)"
        @open-merge="emit('open-merge')"
      />

      <div
        class="preview-stage relative flex min-h-0 min-w-0 flex-1 flex-col"
        :class="{ 'has-rail-inset': stageInsetOpen }"
      >
        <div
          v-if="placementEnabled && panelOpen"
          ref="placementPanelLayer"
          class="absolute right-4 z-30 w-[340px] max-w-[calc(100%-2rem)] overflow-y-auto overscroll-contain rounded-[14px]"
          :style="{
            bottom: `${placementPanelBottom}px`,
            maxHeight: `calc(100% - ${placementPanelBottom + 8}px)`,
          }"
        >
          <PlacementPanel
            ref="placementPanel"
            :disabled="!pdfDocument || Boolean(loadError)"
            :picking="picking"
            :first-corner="firstCorner"
            :placement="placement"
            :page-placement="pagePlacement"
            :page-number="pageNumber"
            :page-size="placementPageSize"
            :has-active-viewport="Boolean(activeViewport)"
            :active-page-ready="activePageReady"
            @toggle-picking="togglePicking"
            @clear-placement="clearPlacement"
            @submit-coordinates="submitCoordinates"
            @close="closePanel"
          />
        </div>

        <div
          v-if="placementEnabled && picking"
          class="pointer-events-none absolute left-1/2 top-3 z-30 w-max max-w-[calc(100%-5rem)] -translate-x-1/2 rounded-md bg-foreground/90 px-3 py-1 text-[11px] leading-relaxed text-background shadow-sm"
          role="status"
        >
          <template v-if="firstCorner">
            已在第 {{ firstCorner.pageNumber }} 页选取首个角点 · 请选择同页的另一个角
          </template>
          <template v-else
            >点选矩形的第一个角<span class="pointer-coarse:hidden"> · Esc 退出</span></template
          >
        </div>

        <div
          ref="scrollArea"
          class="preview-area bg-background focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring"
          :class="{ 'rail-clip-x': railClipX }"
          tabindex="0"
          aria-label="可滚动的 PDF 页面"
        >
          <p v-if="loadError" class="m-2 text-[14px] text-muted-foreground" role="status">
            {{ loadError }}
          </p>
          <PreviewLoadingSkeleton v-else-if="!pdfDocument" />
          <div v-else ref="pagesArea" class="preview-pages">
            <div
              v-for="num in pageNumbers"
              :key="num"
              :ref="(el) => setPageSlot(num, el)"
              :data-page-number="num"
              class="preview-page-slot"
            >
              <div
                :class="{ 'min-[961px]:hidden': resolvedPageCount === 1 }"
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
                :fallback-aspect-ratio="fallbackAspectRatio"
                :markers="markersByPage.get(num) ?? []"
                :xray-markers="xrayMarkersByPage.get(num)"
                :page-geometry="pageGeometriesByPage.get(num)"
                :signature-regions="signatureRegionsByPage.get(num)"
                :placement="placement?.pageIndex === num - 1 ? placement : undefined"
                :stream-events="streamEventsByPage.get(num)"
                @viewport="handlePageViewport"
              />
            </div>
          </div>
        </div>

        <div
          v-if="inspectedControl && xray.textRuns"
          class="pointer-events-none absolute bottom-4 left-4 z-20 max-w-[min(24rem,calc(100%-2rem))] max-[961px]:static max-[961px]:mx-2 max-[961px]:mb-2 max-[961px]:max-w-[calc(100%-1rem)] max-[961px]:self-start"
        >
          <PdfControlProbePanel :control="inspectedControl" />
        </div>

        <PreviewCanvasDock
          ref="previewDock"
          :page-number="pageNumber"
          :page-count="resolvedPageCount"
          :show-guides="showGuides"
          :pin-guides-enabled="pinGuidesEnabled"
          :probe-crosshair="probeCrosshair"
          :probe-diagonal="probeDiagonal"
          :xray="xray"
          :stream-loading="streamLoading"
          :zoom="zoom"
          :placement-enabled="placementEnabled"
          :placement-picking="picking"
          :placement-selected="Boolean(placement)"
          :placement-panel-open="panelOpen"
          @jump-page="jumpToPage"
          @toggle-guides="toggleGuides"
          @toggle-pin="pinGuidesEnabled = !pinGuidesEnabled"
          @update:probe-crosshair="probeCrosshair = $event"
          @update:probe-diagonal="probeDiagonal = $event"
          @update:xray="xray = $event"
          @update:zoom="zoom = $event"
          @toggle-picking="togglePicking"
          @toggle-placement-panel="togglePanel"
          @height="dockHeight = $event"
        />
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
.preview-area.rail-clip-x {
  overflow-x: hidden;
}
@media (min-width: 961px) {
  .preview-stage.has-rail-inset {
    margin-left: 156px;
  }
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
@media (width < 961px) {
  .preview-body {
    flex: none;
    min-height: clamp(14rem, 100dvh - 6.5rem, 20rem);
    height: 64dvh;
  }
  .preview-area {
    padding: 28px 10px 20px;
    overscroll-behavior-y: auto;
  }
}
</style>
