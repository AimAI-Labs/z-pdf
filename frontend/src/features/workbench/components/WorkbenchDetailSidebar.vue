<script setup lang="ts">
import {
  ArrowLeftRight,
  Code2,
  FileSearch,
  Layers,
  PenLine,
  RefreshCw,
  SlidersHorizontal,
  Stamp,
  Stethoscope,
  X,
} from "@lucide/vue";
import { computed, defineAsyncComponent, reactive, shallowRef, useTemplateRef, watch } from "vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { formatBytes } from "@/lib/format";
import FieldEditor from "../FieldEditor.vue";
import type {
  FieldValue,
  Health,
  SigningRequest,
  VerifyResult,
  PdfLayersResult,
  PdfCosNodeResult,
  PdfCosRootResult,
  PdfOcgLayer,
  PdfPreflightResult,
  PdfRawStreamResult,
  PdfResourcesResult,
  PdfRevisionLayer,
  PdfStreamResult,
  PdfXfaResult,
  SignaturePlacement,
  StreamHighlight,
  XfaBindingChange,
  XfaEntry,
  XfaTemplateField,
} from "../api";
import { MAX_SIDEBAR_WIDTH, MIN_SIDEBAR_WIDTH } from "../composables/useResizableSidebar";
import type { PdfSnapshot } from "../composables/useWorkbenchSnapshot";
import TextEditPanel from "../edit/TextEditPanel.vue";
import type { TextEditing } from "../edit/useTextEditing";

const SigningPanel = defineAsyncComponent(() => import("../signing/SigningPanel.vue"));
const LayersInspector = defineAsyncComponent(() => import("../layers/LayersInspector.vue"));
const DiagnosticsInspector = defineAsyncComponent(
  () => import("../diagnostics/DiagnosticsInspector.vue"),
);
const StreamInspector = defineAsyncComponent(() => import("../stream/StreamInspector.vue"));
const CosTreeTab = defineAsyncComponent(() => import("../diagnostics/CosTreeTab.vue"));
const XfaInspector = defineAsyncComponent(() => import("../xfa/XfaInspector.vue"));

const props = defineProps<{
  snapshot: PdfSnapshot;
  documentSnapshot: PdfSnapshot;
  readOnly: boolean;
  revisionInspectError: string;
  health?: Health;
  tab: string;
  textEditOpen: boolean;
  page: number;
  busy: boolean;
  pendingKind?: SigningRequest["kind"];
  inspecting: boolean;
  dirty: boolean;
  isXfaDocument: boolean;
  dynamicXfa: boolean;
  canMockStamp: boolean;
  signaturePlacement?: SignaturePlacement;
  sidebarWidth: number;
  resizingSidebar: boolean;
  // AcroForm
  draft: ReadonlyMap<string, FieldValue>;
  activeField: string | null;
  fieldErrors: ReadonlyMap<string, string>;
  // XFA
  currentXfa?: PdfXfaResult;
  xfaLoading: boolean;
  xfaError: string;
  canEditXfaTemplate: boolean;
  xfaEditDisabledReason: string;
  xfaBindingDraft: ReadonlyMap<string, XfaBindingChange>;
  selectedTemplateNodePath: string | null;
  locatingXfaPath?: string;
  locatedXfa?: { path: string; page: number };
  // Stream
  streamSubTab: string;
  currentStream?: PdfStreamResult;
  streamLoading: boolean;
  streamError: string;
  currentRawStream?: PdfRawStreamResult;
  rawStreamLoading: boolean;
  rawStreamError: string;
  activeStreamKey: string | null;
  hoveredStreamKey: string | null;
  streamRevealToken: number;
  streamKeyword: string;
  activeRawCosTarget: { objRef: string; token: number } | null;
  cosRoot?: PdfCosRootResult;
  cosRootLoading: boolean;
  cosRootError: string;
  cosNodes: ReadonlyMap<string, PdfCosNodeResult>;
  cosLoadingRefs: ReadonlySet<string>;
  cosErrors: ReadonlyMap<string, string>;
  activeCosTarget: { objNum: number; genNum: number; token: number } | null;
  // Layers
  currentLayers?: PdfLayersResult;
  layersLoading: boolean;
  layersError: string;
  activeRevision: number | null;
  ocgLayers: readonly PdfOcgLayer[];
  ocgError: string;
  ocgVisibility: ReadonlyMap<string, boolean>;
  // 文本编辑
  textEditing: TextEditing;
  // 诊断与审计
  diagnosticsSubTab: string;
  preflight?: PdfPreflightResult;
  preflightLoading: boolean;
  preflightError: string;
  resources?: PdfResourcesResult;
  resourcesLoading: boolean;
  resourcesError: string;
}>();

// Reka 保留隐藏的面板。首次访问时才挂载内容，切换标签时保留本份文档的输入与滚动位置。
const openedTabs = reactive(new Set<string>());
watch(
  [() => props.documentSnapshot.key, () => props.tab, () => props.streamSubTab],
  ([key, tab, streamTab], [previousKey]) => {
    if (key !== previousKey) openedTabs.clear();
    openedTabs.add(tab);
    if (tab === "stream" && streamTab === "cos") openedTabs.add("cos");
  },
  { immediate: true },
);

const verification = shallowRef<VerifyResult>();
watch(
  () => props.snapshot?.key,
  () => {
    verification.value = undefined;
  },
);

const emit = defineEmits<{
  "update:tab": [tab: string];
  "update:page": [page: number];
  "update:stream-keyword": [keyword: string];
  "sidebar-pointerdown": [event: PointerEvent];
  "sidebar-pointermove": [event: PointerEvent];
  "sidebar-pointerup": [event: PointerEvent];
  "sidebar-dblclick": [];
  "sidebar-keydown": [event: KeyboardEvent];
  inspect: [];
  "open-base64": [];
  // AcroForm
  "field-change": [name: string, value: FieldValue];
  "field-locate": [name: string, page: number];
  "field-save": [];
  // XFA
  "xfa-retry": [];
  "xfa-locate": [XfaEntry];
  "xfa-locate-template": [XfaTemplateField];
  "xfa-select-template": [nodePath: string | null];
  "xfa-update-binding": [nodePath: string, change: XfaBindingChange | undefined];
  "xfa-reset-bindings": [];
  "xfa-apply-bindings": [exportAfter: boolean];
  // Signing
  "submit-signing": [request: SigningRequest];
  "signature-locate": [fieldName: string, page: number];
  // Stream
  "update:stream-sub-tab": [tab: string];
  "stream-retry": [];
  "stream-raw-request": [];
  "stream-raw-retry": [];
  "stream-select": [payload: StreamHighlight & { eventIndex: number }];
  "stream-hover": [payload: (StreamHighlight & { eventIndex: number }) | undefined];
  "stream-retry-cos-root": [];
  "stream-load-cos-node": [objNum: number, genNum: number, includeStream: boolean];
  "open-cos-ref": [objRef: string];
  "open-raw-cos-ref": [objRef: string];
  // Layers
  "layers-retry": [];
  "layers-select-revision": [revision: number | null];
  "layers-download-revision": [layer: PdfRevisionLayer];
  "layers-copy-revision-base64": [layer: PdfRevisionLayer];
  "layers-toggle-ocg": [layer: PdfOcgLayer];
  "layers-solo-ocg": [layer: PdfOcgLayer];
  "layers-reset-ocg": [];
  "layers-retry-ocg": [];
  // 文本编辑
  "text-edit-apply": [downloadAfter: boolean];
  "text-edit-clear": [];
  "close-text-edit": [];
  // 诊断与审计
  "update:diagnostics-sub-tab": [tab: string];
  "diagnostics-retry-preflight": [];
  "diagnostics-retry-resources": [];
  "diagnostics-locate-field": [fieldName: string];
}>();

const fieldEditor = useTemplateRef<InstanceType<typeof FieldEditor>>("fieldEditor");
const emptyBindings = new Map<string, XfaBindingChange>();
const emptyErrors = new Map<string, string>();

const layersTabTitle = computed(() => {
  const layers = props.currentLayers;
  if (!layers) return "PDF 分层与增量修订";
  const count = props.ocgLayers.length;
  const ocgPart = count > 0 ? ` · ${count} 个 OCG 图层` : "";
  return `${layers.historyTruncated ? "仅显示最近" : "共"} ${layers.revisionCount} 个修订层 · 总计 ${formatBytes(layers.totalBytes)}${ocgPart}`;
});

const currentPageRotation = computed(
  () => props.documentSnapshot.inspected?.pages?.[props.page - 1]?.rotation ?? 0,
);

function focusField(index: number): void {
  fieldEditor.value?.focusField(index);
}

defineExpose({ focusField });
</script>

<template>
  <div class="details relative flex min-h-0 min-w-0 flex-col border-l border-border bg-card">
    <div
      role="separator"
      aria-orientation="vertical"
      aria-label="调整右侧栏宽度"
      :aria-valuenow="sidebarWidth"
      :aria-valuemin="MIN_SIDEBAR_WIDTH"
      :aria-valuemax="MAX_SIDEBAR_WIDTH"
      tabindex="0"
      class="group/sidebar-resize absolute inset-y-0 -left-1 z-20 w-2 cursor-col-resize touch-none bg-transparent outline-none max-[960px]:hidden"
      @pointerdown="emit('sidebar-pointerdown', $event)"
      @pointermove="emit('sidebar-pointermove', $event)"
      @pointerup="emit('sidebar-pointerup', $event)"
      @pointercancel="emit('sidebar-pointerup', $event)"
      @dblclick="emit('sidebar-dblclick')"
      @keydown="emit('sidebar-keydown', $event)"
    >
      <span
        aria-hidden="true"
        class="pointer-events-none absolute inset-y-0 left-1/2 w-px -translate-x-1/2 transition-colors duration-150 group-hover/sidebar-resize:bg-foreground/25 group-focus-visible/sidebar-resize:bg-foreground/35"
        :class="resizingSidebar ? 'bg-foreground/40' : 'bg-transparent'"
      />
    </div>

    <template v-if="documentSnapshot.inspected">
      <div v-if="textEditOpen" class="flex min-h-0 min-w-0 flex-1 flex-col">
        <div
          class="flex shrink-0 items-center justify-between gap-2 border-b border-foreground/[0.06] bg-card px-3.5 py-2.5"
        >
          <div class="flex items-center gap-1.5 text-[13px] font-semibold text-foreground">
            <PenLine class="size-3.5 text-primary" />
            <span>页面文本编辑</span>
          </div>
          <Button type="button" variant="outline" size="xs" @click="emit('close-text-edit')">
            <X class="size-3" />
            退出编辑
          </Button>
        </div>
        <div class="detail-panel-flex p-4">
          <TextEditPanel
            :editing="textEditing"
            :page="page"
            :page-count="documentSnapshot.inspected.pageCount"
            :page-rotation="currentPageRotation"
            :busy="busy"
            :inspecting="inspecting"
            :write-enabled="health?.features.writeEnabled === true"
            :has-signature="documentSnapshot.inspected.hasSignature === true"
            @apply="emit('text-edit-apply', $event)"
            @clear="emit('text-edit-clear')"
            @goto-page="emit('update:page', $event)"
          />
        </div>
      </div>

      <Tabs
        v-show="!textEditOpen"
        :model-value="tab"
        activation-mode="manual"
        :unmount-on-hide="false"
        class="flex min-h-0 min-w-0 flex-1 flex-col"
        @update:model-value="emit('update:tab', String($event))"
      >
        <div class="shrink-0 border-b border-foreground/[0.06] bg-card px-3 py-2.5">
          <TabsList
            aria-label="文档详情"
            class="@container max-[961px]:[&>button]:min-h-11 max-[961px]:[&>button]:text-[13px] [&_svg]:@max-[21rem]:hidden"
          >
            <TabsTrigger value="fields" class="gap-1 px-1 text-[11.5px] sm:text-[12px]">
              <SlidersHorizontal class="size-3.5 shrink-0" />
              字段
            </TabsTrigger>
            <TabsTrigger value="signing" class="gap-1 px-1 text-[11.5px] sm:text-[12px]">
              <Stamp class="size-3.5 shrink-0" />
              签章
            </TabsTrigger>
            <TabsTrigger
              value="layers"
              class="gap-1 px-1 text-[11.5px] sm:text-[12px]"
              :title="layersTabTitle"
            >
              <Layers class="size-3.5 shrink-0" />
              分层
              <span
                v-if="currentLayers"
                class="rounded-full bg-foreground/[0.08] px-1 text-[10px] font-semibold tabular-nums leading-4 text-foreground/80"
              >
                {{ currentLayers.revisionCount }}
              </span>
            </TabsTrigger>
            <TabsTrigger value="stream" class="gap-1 px-1 text-[11.5px] sm:text-[12px]">
              <Code2 class="size-3.5 shrink-0" />
              数据流
            </TabsTrigger>
            <TabsTrigger value="diagnostics" class="gap-1 px-1 text-[11.5px] sm:text-[12px]">
              <Stethoscope class="size-3.5 shrink-0" />
              诊断
            </TabsTrigger>
          </TabsList>
        </div>
        <TabsContent
          v-if="!snapshot.inspected && tab !== 'layers'"
          :value="tab"
          class="detail-panel p-4"
        >
          <div v-if="revisionInspectError" class="space-y-2" role="alert">
            <InfoNotice tone="warn" title="修订层解析失败" :description="revisionInspectError" />
            <Button type="button" variant="outline" size="xs" @click="emit('inspect')">
              <RefreshCw class="size-3" />
              重试解析
            </Button>
          </div>
          <p v-else class="py-6 text-center text-[12px] text-muted-foreground" role="status">
            正在解析当前修订层…
          </p>
        </TabsContent>
        <TabsContent v-if="snapshot.inspected" value="fields" class="detail-panel p-4">
          <XfaInspector
            v-if="isXfaDocument"
            :key="snapshot.key"
            :xfa="currentXfa"
            :loading="xfaLoading"
            :error="xfaError"
            :filename="snapshot.filename"
            :active="tab === 'fields' && !textEditOpen"
            :dynamic-xfa="dynamicXfa"
            :can-edit-template="canEditXfaTemplate"
            :edit-disabled-reason="xfaEditDisabledReason"
            :busy="busy || inspecting"
            :binding-draft="readOnly ? emptyBindings : xfaBindingDraft"
            :selected-template-node-path="selectedTemplateNodePath"
            :locating-path="locatingXfaPath"
            :located-field="locatedXfa"
            @retry="emit('xfa-retry')"
            @locate="emit('xfa-locate', $event)"
            @locate-template="emit('xfa-locate-template', $event)"
            @select-template="emit('xfa-select-template', $event)"
            @update-binding="(path, change) => emit('xfa-update-binding', path, change)"
            @reset-bindings="emit('xfa-reset-bindings')"
            @apply-bindings="emit('xfa-apply-bindings', $event)"
          />
          <FieldEditor
            v-else
            ref="fieldEditor"
            :view="snapshot.inspected"
            :filename="snapshot.filename"
            :draft="draft"
            :active="activeField"
            :errors="readOnly ? emptyErrors : fieldErrors"
            :busy="busy || inspecting"
            :read-only="readOnly"
            @change="(name, value) => emit('field-change', name, value)"
            @locate="(name, targetPage) => emit('field-locate', name, targetPage)"
            @save="emit('field-save')"
          />
        </TabsContent>
        <TabsContent v-if="snapshot.inspected" value="signing" class="detail-panel-flex p-4">
          <SigningPanel
            v-if="openedTabs.has('signing')"
            :snapshot-key="snapshot.key"
            :cache-key="snapshot.cacheKey"
            :bytes="snapshot.bytes"
            :filename="snapshot.filename"
            :inspected="snapshot.inspected"
            :signed-by-workbench="snapshot.kind === 'SIGNED'"
            :mock-stamped-by-workbench="snapshot.kind === 'MOCK_STAMPED'"
            :enabled="!readOnly && health?.features.signingEnabled === true"
            :write-enabled="!readOnly && health?.features.writeEnabled === true"
            :can-mock-stamp="canMockStamp"
            :blocked="busy || inspecting"
            :unsaved="!readOnly && dirty"
            :placement="signaturePlacement"
            :pending-kind="pendingKind"
            @submit="emit('submit-signing', $event)"
            @verified="verification = $event"
            @locate-signature="(name, targetPage) => emit('signature-locate', name, targetPage)"
          />
        </TabsContent>
        <TabsContent value="layers" class="detail-panel-flex p-4">
          <LayersInspector
            v-if="openedTabs.has('layers')"
            :key="documentSnapshot.key"
            :layers="currentLayers"
            :bytes="documentSnapshot.bytes"
            :loading="layersLoading"
            :error="layersError"
            :active-revision="activeRevision"
            :ocg-visibility="ocgVisibility"
            :ocg-layers="ocgLayers"
            :ocg-error="ocgError"
            :busy="busy || inspecting"
            :active="tab === 'layers' && !textEditOpen"
            @retry="emit('layers-retry')"
            @select-revision="emit('layers-select-revision', $event)"
            @download-revision="emit('layers-download-revision', $event)"
            @copy-revision-base64="emit('layers-copy-revision-base64', $event)"
            @toggle-ocg="emit('layers-toggle-ocg', $event)"
            @solo-ocg="emit('layers-solo-ocg', $event)"
            @reset-ocg="emit('layers-reset-ocg')"
            @retry-ocg="emit('layers-retry-ocg')"
          />
        </TabsContent>
        <TabsContent
          v-if="snapshot.inspected"
          value="stream"
          class="min-h-0 flex-1 flex-col p-4 data-[state=active]:flex max-[960px]:h-[max(26rem,70dvh)] max-[960px]:flex-none"
        >
          <StreamInspector
            v-if="openedTabs.has('stream')"
            :key="snapshot.key"
            :sub-tab="streamSubTab"
            :dynamic-xfa="dynamicXfa"
            :stream="currentStream"
            :loading="streamLoading"
            :error="streamError"
            :raw-stream="currentRawStream"
            :raw-loading="rawStreamLoading"
            :raw-error="rawStreamError"
            :filename="snapshot.filename"
            :page-number="page"
            :selected-key="activeStreamKey"
            :hovered-key="hoveredStreamKey"
            :reveal-token="streamRevealToken"
            :keyword="streamKeyword"
            :active="tab === 'stream' && !textEditOpen"
            :raw-cos-target="activeRawCosTarget"
            @update:sub-tab="emit('update:stream-sub-tab', $event)"
            @update:keyword="emit('update:stream-keyword', $event)"
            @retry="emit('stream-retry')"
            @request-raw="emit('stream-raw-request')"
            @retry-raw="emit('stream-raw-retry')"
            @select="emit('stream-select', $event)"
            @hover="emit('stream-hover', $event)"
            @jump-page="emit('update:page', $event)"
            @open-cos-ref="emit('open-cos-ref', $event)"
          >
            <template #cos>
              <CosTreeTab
                v-if="openedTabs.has('cos')"
                :root="cosRoot"
                :loading="cosRootLoading"
                :error="cosRootError"
                :nodes="cosNodes"
                :loading-refs="cosLoadingRefs"
                :errors="cosErrors"
                :active-target="activeCosTarget"
                @retry="emit('stream-retry-cos-root')"
                @load-node="(n, g, s) => emit('stream-load-cos-node', n, g, s)"
                @focus-ref="emit('open-cos-ref', $event)"
                @locate-raw-ref="emit('open-raw-cos-ref', $event)"
              />
            </template>
          </StreamInspector>
        </TabsContent>
        <TabsContent v-if="snapshot.inspected" value="diagnostics" class="detail-panel-flex p-4">
          <DiagnosticsInspector
            v-if="openedTabs.has('diagnostics')"
            :key="snapshot.key"
            :snapshot="snapshot"
            :layers="currentLayers"
            :verification="verification"
            :layers-loading="layersLoading"
            :sub-tab="diagnosticsSubTab"
            :preflight="preflight"
            :preflight-loading="preflightLoading"
            :preflight-error="preflightError"
            :resources="resources"
            :resources-loading="resourcesLoading"
            :resources-error="resourcesError"
            @update:sub-tab="emit('update:diagnostics-sub-tab', $event)"
            @retry-preflight="emit('diagnostics-retry-preflight')"
            @retry-resources="emit('diagnostics-retry-resources')"
            @open-cos-ref="emit('open-cos-ref', $event)"
            @locate-field="emit('diagnostics-locate-field', $event)"
            @jump-page="emit('update:page', $event)"
          />
        </TabsContent>
      </Tabs>
    </template>

    <div v-else class="flex min-h-0 min-w-0 flex-1 flex-col items-start justify-center gap-3.5 p-7">
      <StatusBadge tone="ok">仅本地预览</StatusBadge>
      <h3 class="text-[17px] font-semibold tracking-[-0.018em] text-foreground">
        尚未上传服务端解析
      </h3>
      <p class="text-[14px] leading-relaxed tracking-[-0.012em] text-muted-foreground">
        当前 PDF 仅在浏览器内存中离线渲染。如需识别 AcroForm
        字段、修改表单值或执行签章与验签，请按需触发解析。
      </p>
      <div class="flex flex-wrap items-center gap-2.5 pt-1">
        <Button
          type="button"
          variant="default"
          size="sm"
          :disabled="busy || inspecting"
          @click="emit('inspect')"
        >
          <FileSearch class="size-3.5" />
          {{ inspecting ? "正在解析…" : "解析字段与签章" }}
        </Button>
        <Button type="button" variant="outline" size="sm" @click="emit('open-base64')">
          <ArrowLeftRight class="size-3.5" />
          打开 PDF ⇄ Base64
        </Button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.detail-panel {
  flex: 1 1 0%;
  min-height: 0;
  overflow: auto;
  overscroll-behavior: contain;
  scrollbar-gutter: stable;
}

/* 文本编辑面板自带滚动区，容器只负责给高度，避免底部操作按钮被内容推出视口。 */
.detail-panel-flex {
  display: flex;
  flex: 1 1 0%;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}

@media (width < 961px) {
  .details {
    border-left: 0;
    border-top: 1px solid var(--border);
  }
  .details :deep(input:is([type="text"], [type="number"], [type="search"])) {
    min-width: 0;
    min-height: 2.5rem;
    font-size: 1rem;
  }
  .detail-panel {
    max-height: max(22rem, 70dvh);
    overscroll-behavior-y: auto;
  }
  .detail-panel-flex {
    max-height: max(22rem, 70dvh);
  }
}
</style>
