<script setup lang="ts">
import {
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Download,
  Eye,
  EyeOff,
  History,
  RefreshCw,
  RotateCcw,
} from "@lucide/vue";
import {
  SliderRange,
  SliderRoot,
  SliderThumb,
  SliderTrack,
  TabsContent,
  TabsList,
  TabsRoot,
  TabsTrigger,
} from "reka-ui";
import { computed, ref, useTemplateRef, watch } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Collapsible, CollapsibleContent } from "@/components/ui/collapsible";
import { formatBytes } from "@/lib/format";
import type { PdfLayersResult, PdfOcgLayer, PdfRevisionLayer, RevisionLayerKind } from "../api";
import RevisionStream from "./RevisionStream.vue";
import { groupRevisionObjects, type ObjectKindCategory } from "./revisionObjectLabels";

const props = defineProps<{
  layers?: PdfLayersResult;
  bytes: Uint8Array;
  loading: boolean;
  error: string;
  activeRevision: number | null;
  ocgLayers: readonly PdfOcgLayer[];
  ocgError: string;
  ocgVisibility: ReadonlyMap<string, boolean>;
  busy: boolean;
  active: boolean;
}>();

const emit = defineEmits<{
  retry: [];
  "select-revision": [revision: number | null];
  "download-revision": [layer: PdfRevisionLayer];
  "toggle-ocg": [layer: PdfOcgLayer];
  "solo-ocg": [layer: PdfOcgLayer];
  "reset-ocg": [];
  "retry-ocg": [];
}>();

const revisionSection = useTemplateRef<HTMLElement>("revisionSection");
const selectedRevision = ref<number | null>(null);
const objectsExpanded = ref(false);
const selectedObjectKind = ref<string | null>(null);

watch(
  () => props.layers?.sha256,
  () => {
    const revisions = props.layers?.revisions ?? [];
    if (
      props.activeRevision !== null &&
      revisions.some((item) => item.revision === props.activeRevision)
    ) {
      selectedRevision.value = props.activeRevision;
      return;
    }
    selectedRevision.value = revisions[0]?.revision ?? null;
  },
  { immediate: true },
);

watch(
  () => props.activeRevision,
  (revision) => {
    if (revision !== null && props.layers?.revisions.some((item) => item.revision === revision)) {
      selectedRevision.value = revision;
    }
  },
);

const selectedLayer = computed(() => {
  const revisions = props.layers?.revisions ?? [];
  return revisions.find((item) => item.revision === selectedRevision.value) ?? revisions[0] ?? null;
});

const selectedRevisionValue = computed(() =>
  selectedLayer.value ? String(selectedLayer.value.revision) : "",
);

const groupedChangedObjects = computed(() =>
  selectedLayer.value ? groupRevisionObjects(selectedLayer.value.changedObjects) : [],
);

const visibleObjectGroups = computed(() => {
  if (!selectedObjectKind.value) return groupedChangedObjects.value;
  return groupedChangedObjects.value.filter((group) => group.kind === selectedObjectKind.value);
});

const CATEGORY_CHIP_CLASS: Record<ObjectKindCategory, string> = {
  signature:
    "border-emerald-600/30 bg-emerald-500/10 text-emerald-800 dark:border-emerald-400/30 dark:text-emerald-200",
  form: "border-amber-600/30 bg-amber-500/10 text-amber-800 dark:border-amber-400/30 dark:text-amber-200",
  stream: "border-sky-600/30 bg-sky-500/10 text-sky-800 dark:border-sky-400/30 dark:text-sky-200",
  structure: "border-foreground/15 bg-card text-foreground/85",
  neutral: "border-foreground/[0.08] bg-card text-muted-foreground",
};

function toggleObjectGroupChip(kind: string) {
  if (selectedObjectKind.value === kind && objectsExpanded.value) {
    selectedObjectKind.value = null;
    return;
  }
  selectedObjectKind.value = kind;
  objectsExpanded.value = true;
}

function toggleObjectsExpanded() {
  objectsExpanded.value = !objectsExpanded.value;
  if (!objectsExpanded.value) {
    selectedObjectKind.value = null;
  }
}

function handleSelectTab(value: unknown) {
  const next = Number(value);
  if (Number.isFinite(next)) {
    selectedRevision.value = next;
  }
}

const timelineIndex = computed(() => {
  const revisions = props.layers?.revisions ?? [];
  const current = selectedLayer.value?.revision ?? 1;
  const idx = revisions.findIndex((item) => item.revision === current);
  return idx >= 0 ? idx + 1 : 1;
});

function selectLayerByTimelineStep(step: number, commitPreview: boolean) {
  const revisions = props.layers?.revisions ?? [];
  if (revisions.length === 0) return;
  const clamped = Math.min(Math.max(1, Math.round(step)), revisions.length);
  const target = revisions[clamped - 1];
  if (!target) return;
  selectedRevision.value = target.revision;
  if (commitPreview && target.extractable && !props.busy) {
    emit("select-revision", target.revision);
  }
}

function stepTimeline(delta: number) {
  selectLayerByTimelineStep(timelineIndex.value + delta, true);
}

function deltaSharePercent(layer: PdfRevisionLayer): number {
  const total = props.layers?.totalBytes ?? 0;
  if (total <= 0) return 0;
  return Math.max(2, Math.min(100, Math.round((layer.deltaBytes / total) * 100)));
}

watch(
  selectedRevision,
  (rev) => {
    objectsExpanded.value = false;
    selectedObjectKind.value = null;
    if (rev === null) return;
    const target = revisionSection.value?.querySelector<HTMLElement>(
      `[data-revision-tab="${rev}"]`,
    );
    target?.scrollIntoView({ block: "nearest", inline: "nearest" });
  },
  { flush: "post" },
);

function handleStripWheel(event: WheelEvent) {
  const el = event.currentTarget;
  if (!(el instanceof HTMLElement)) return;
  if (el.scrollWidth <= el.clientWidth) return;
  if (event.ctrlKey || Math.abs(event.deltaY) <= Math.abs(event.deltaX)) return;
  el.scrollLeft += event.deltaY;
  event.preventDefault();
}

const KIND_BADGE_TONE: Record<RevisionLayerKind, "ok" | "warn" | undefined> = {
  ORIGINAL: undefined,
  SIGNATURE: "ok",
  DSS_LTV: "ok",
  FORM_EDIT: "warn",
  CONTENT_UPDATE: "warn",
  INCREMENTAL_UPDATE: undefined,
};

const KIND_DOT_CLASS: Record<RevisionLayerKind, string> = {
  ORIGINAL: "bg-muted-foreground/70",
  SIGNATURE: "bg-emerald-600",
  DSS_LTV: "bg-emerald-600",
  FORM_EDIT: "bg-amber-600",
  CONTENT_UPDATE: "bg-amber-600",
  INCREMENTAL_UPDATE: "bg-muted-foreground/70",
};

const XREF_LABELS: Record<string, string> = {
  XREF_TABLE: "交叉引用表",
  XREF_STREAM: "交叉引用流",
  HYBRID: "混合交叉引用",
};

function isOcgVisible(layer: PdfOcgLayer): boolean {
  if (props.ocgVisibility.has(layer.id)) return props.ocgVisibility.get(layer.id) === true;
  const nameKey = `name:${layer.name}`;
  if (props.ocgVisibility.has(nameKey)) return props.ocgVisibility.get(nameKey) === true;
  return layer.defaultVisible;
}

function formatDateTime(value: string | null) {
  if (!value) return null;
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString();
}
</script>

<template>
  <section class="flex min-h-0 min-w-0 flex-1 flex-col gap-3.5" aria-label="PDF 分层解析与拆分">
    <p
      v-if="loading && !layers"
      class="rounded-md border border-foreground/[0.08] bg-background px-3 py-6 text-center text-[12px] text-muted-foreground"
      role="status"
    >
      正在扫描 PDF 增量修订与可选内容图层…
    </p>

    <div
      v-else-if="error && !layers"
      class="space-y-2 rounded-md border border-destructive/25 bg-destructive/[0.05] px-3 py-3 text-[12px] text-destructive"
      role="alert"
    >
      <p>{{ error }}</p>
      <Button type="button" variant="outline" size="xs" @click="emit('retry')">
        <RefreshCw class="size-3" />
        重试解析
      </Button>
    </div>

    <div
      v-else-if="layers"
      class="flex min-h-0 min-w-0 flex-1 flex-col gap-3 overflow-y-auto overscroll-contain pr-0.5 [scrollbar-gutter:stable]"
    >
      <section
        ref="revisionSection"
        class="flex min-w-0 flex-[1_0_auto] flex-col gap-2"
        aria-label="增量修订层"
      >
        <div class="flex shrink-0 flex-wrap items-center justify-between gap-2">
          <h3
            class="text-[12px] font-semibold tracking-[-0.01em] text-foreground"
            :title="`共 ${layers.revisionCount} 个修订层 · 总计 ${formatBytes(layers.totalBytes)}`"
          >
            增量修订层（按保存/签章顺序）
          </h3>
          <Button
            v-if="activeRevision !== null"
            type="button"
            variant="secondary"
            size="xs"
            :disabled="busy"
            @click="emit('select-revision', null)"
          >
            <RotateCcw class="size-3" />
            返回完整文档
          </Button>
        </div>

        <TabsRoot
          v-if="selectedLayer"
          :model-value="selectedRevisionValue"
          class="flex min-h-0 min-w-0 flex-1 flex-col gap-2"
          @update:model-value="handleSelectTab"
        >
          <div
            v-if="layers.revisions.length > 1"
            class="grid gap-1.5 rounded-[11px] border border-foreground/[0.08] bg-card/85 p-3"
            aria-label="修订层时间轴滑块"
          >
            <div class="flex flex-wrap items-center justify-between gap-2 text-[11px]">
              <span
                class="inline-flex items-center gap-1.5 font-semibold tracking-[-0.01em] text-foreground"
              >
                <History class="size-3 text-primary" aria-hidden="true" />
                时间轴 · Rev {{ selectedLayer.revision }}/{{ layers.revisionCount }}
              </span>
              <span class="font-mono text-[10px] tabular-nums text-muted-foreground">
                +{{ formatBytes(selectedLayer.deltaBytes) }} ({{
                  deltaSharePercent(selectedLayer)
                }}%) · {{ selectedLayer.label }}
              </span>
            </div>

            <div class="flex items-center gap-1.5">
              <button
                type="button"
                aria-label="上一修订层"
                title="切换到上一修订层预览"
                :disabled="busy || timelineIndex <= 1"
                class="inline-flex size-6 shrink-0 items-center justify-center rounded-[7px] border border-foreground/[0.08] bg-background text-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40"
                @click="stepTimeline(-1)"
              >
                <ChevronLeft class="size-3.5" />
              </button>

              <SliderRoot
                :model-value="[timelineIndex]"
                :min="1"
                :max="layers.revisions.length"
                :step="1"
                :disabled="busy"
                class="relative flex h-6 flex-1 touch-none items-center select-none"
                @update:model-value="
                  $event?.[0] !== undefined && selectLayerByTimelineStep($event[0], false)
                "
                @value-commit="
                  $event?.[0] !== undefined && selectLayerByTimelineStep($event[0], true)
                "
              >
                <SliderTrack
                  class="relative h-1.5 w-full overflow-hidden rounded-full bg-foreground/[0.1]"
                >
                  <SliderRange class="absolute h-full rounded-full bg-primary" />
                </SliderTrack>
                <SliderThumb
                  aria-label="拖动切换修订层预览"
                  :aria-valuetext="`第 ${selectedLayer.revision} 层：${selectedLayer.label}，增量 ${formatBytes(selectedLayer.deltaBytes)}`"
                  class="block size-3.5 rounded-full border-[2.5px] border-primary bg-card transition-transform duration-150 active:scale-110 motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
                />
              </SliderRoot>

              <button
                type="button"
                aria-label="下一修订层"
                title="切换到下一修订层预览"
                :disabled="busy || timelineIndex >= layers.revisions.length"
                class="inline-flex size-6 shrink-0 items-center justify-center rounded-[7px] border border-foreground/[0.08] bg-background text-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40"
                @click="stepTimeline(1)"
              >
                <ChevronRight class="size-3.5" />
              </button>
            </div>

            <div
              class="flex h-1.5 w-full overflow-hidden rounded-full bg-muted/70"
              title="各修订层增量体积占比分布"
            >
              <button
                v-for="layer in layers.revisions"
                :key="`bar-${layer.revision}`"
                type="button"
                :title="`Rev ${layer.revision} (${layer.label})：+${formatBytes(layer.deltaBytes)}`"
                class="h-full border-r border-background/80 transition-opacity last:border-r-0 hover:opacity-100"
                :class="[
                  KIND_DOT_CLASS[layer.kind],
                  selectedLayer.revision === layer.revision ? 'opacity-100' : 'opacity-40',
                ]"
                :style="{ flexGrow: Math.max(1, layer.deltaBytes) }"
                @click="
                  selectedRevision = layer.revision;
                  layer.extractable && !busy && emit('select-revision', layer.revision);
                "
              ></button>
            </div>
          </div>

          <TabsList
            aria-label="增量修订层列表"
            class="flex shrink-0 snap-x snap-proximity items-stretch gap-1.5 overflow-x-auto overscroll-x-contain pb-1 [scrollbar-width:thin]"
            @wheel="handleStripWheel"
          >
            <TabsTrigger
              v-for="layer in layers.revisions"
              :key="layer.revision"
              :value="String(layer.revision)"
              :data-revision-tab="layer.revision"
              :title="`第 ${layer.revision}/${layers.revisionCount} 层 · ${layer.label} · 本层 +${formatBytes(layer.deltaBytes)} / 总计 ${formatBytes(layers.totalBytes)}`"
              class="relative flex shrink-0 snap-start flex-col items-start gap-0.5 rounded-md border px-2.5 py-1.5 text-left transition-colors duration-150 focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring data-[state=inactive]:border-foreground/[0.08] data-[state=inactive]:bg-background data-[state=inactive]:text-muted-foreground data-[state=inactive]:hover:border-foreground/20 data-[state=inactive]:hover:text-foreground data-[state=active]:border-primary/50 data-[state=active]:bg-primary/[0.06] data-[state=active]:text-foreground after:pointer-events-none after:absolute after:inset-x-2 after:bottom-0 after:border-b-2 after:border-transparent data-[state=active]:after:border-primary"
            >
              <div class="flex w-full items-center justify-between gap-2">
                <span class="inline-flex items-center gap-1.5 font-mono text-[11px] font-semibold">
                  <span
                    class="size-1.5 shrink-0 rounded-full"
                    :class="KIND_DOT_CLASS[layer.kind]"
                    aria-hidden="true"
                  />
                  {{ layer.revision }}/{{ layers.revisionCount }}
                </span>
                <Eye
                  v-if="activeRevision === layer.revision"
                  class="size-3 shrink-0 text-primary"
                  aria-label="当前拆分预览中"
                />
              </div>
              <span class="whitespace-nowrap text-[11px] font-medium leading-tight">
                {{ layer.label }}
              </span>
              <span class="font-mono text-[10px] tabular-nums leading-tight text-muted-foreground">
                +{{ formatBytes(layer.deltaBytes) }}
              </span>
            </TabsTrigger>
          </TabsList>

          <TabsContent
            :value="selectedRevisionValue"
            class="flex min-h-0 min-w-0 flex-1 flex-col gap-2 rounded-md border p-3 text-[12px] outline-none transition-colors"
            :class="
              activeRevision === selectedLayer.revision
                ? 'border-primary/50 bg-primary/[0.05]'
                : 'border-foreground/[0.08] bg-background'
            "
          >
            <div class="flex shrink-0 flex-wrap items-center justify-between gap-2">
              <div class="flex flex-wrap items-center gap-1.5">
                <span
                  class="font-mono text-[11px] font-semibold text-muted-foreground"
                  :title="`总计 ${formatBytes(layers.totalBytes)}`"
                >
                  第 {{ selectedLayer.revision }}/{{ layers.revisionCount }} 层
                </span>
                <StatusBadge :tone="KIND_BADGE_TONE[selectedLayer.kind]">
                  {{ selectedLayer.label }}
                </StatusBadge>
              </div>
              <div v-if="selectedLayer.extractable" class="flex flex-wrap items-center gap-1.5">
                <Button
                  type="button"
                  size="xs"
                  :disabled="busy"
                  :variant="activeRevision === selectedLayer.revision ? 'default' : 'outline'"
                  @click="
                    emit(
                      'select-revision',
                      activeRevision === selectedLayer.revision ? null : selectedLayer.revision,
                    )
                  "
                >
                  <Eye class="size-3" />
                  {{ activeRevision === selectedLayer.revision ? "退出预览" : "拆分预览此层" }}
                </Button>
                <Button
                  type="button"
                  variant="outline"
                  size="xs"
                  @click="emit('download-revision', selectedLayer)"
                >
                  <Download class="size-3" />
                  下载此层
                </Button>
              </div>
            </div>

            <p class="shrink-0 text-[11px] leading-relaxed text-muted-foreground">
              {{ selectedLayer.summary }}
            </p>

            <div
              class="flex shrink-0 flex-wrap gap-x-2.5 gap-y-0.5 font-mono text-[10px] tabular-nums text-muted-foreground"
            >
              <span>
                +{{ formatBytes(selectedLayer.deltaBytes) }} /
                {{ formatBytes(selectedLayer.cumulativeBytes) }}
              </span>
              <span>{{ selectedLayer.pageCount }} 页</span>
              <span v-if="selectedLayer.pdfVersion">PDF {{ selectedLayer.pdfVersion }}</span>
              <span v-if="selectedLayer.xrefType">
                {{ XREF_LABELS[selectedLayer.xrefType] ?? selectedLayer.xrefType }}
              </span>
              <span
                >偏移 {{ selectedLayer.byteStart.toLocaleString() }}..{{
                  selectedLayer.byteEnd.toLocaleString()
                }}</span
              >
              <span>变更对象 {{ selectedLayer.changedObjectCount }}</span>
            </div>

            <ul v-if="selectedLayer.addedSignatures.length > 0" class="grid shrink-0 gap-1">
              <li
                v-for="(sig, sIdx) in selectedLayer.addedSignatures"
                :key="`${sig.fieldName}-${sIdx}`"
                class="flex flex-wrap items-center justify-between gap-1 rounded-sm border border-emerald-600/20 bg-emerald-50/70 px-2 py-1 text-[11px] text-emerald-900 dark:border-emerald-400/25 dark:bg-emerald-500/10 dark:text-emerald-200"
              >
                <span class="font-medium break-all">
                  {{ sig.signerName || sig.fieldName }}
                </span>
                <span class="font-mono text-[10px] tabular-nums">
                  {{ sig.subFilter ?? "Signature" }}
                  <template v-if="sig.signedAt"> · {{ formatDateTime(sig.signedAt) }}</template>
                </span>
              </li>
            </ul>

            <Collapsible
              v-if="selectedLayer.changedObjects.length > 0"
              :open="objectsExpanded"
              class="grid shrink-0 gap-1.5 border-t border-foreground/[0.07] pt-2"
            >
              <div class="flex flex-wrap items-center justify-between gap-2">
                <span class="text-[11px] font-medium text-foreground">
                  本层新增/覆盖对象
                  <span class="font-normal tabular-nums text-muted-foreground">
                    <template
                      v-if="selectedLayer.changedObjectCount > selectedLayer.changedObjects.length"
                    >
                      （展示前 {{ selectedLayer.changedObjects.length }} / 共
                      {{ selectedLayer.changedObjectCount }} 个）
                    </template>
                    <template v-else>（共 {{ selectedLayer.changedObjectCount }} 个）</template>
                  </span>
                </span>
                <button
                  type="button"
                  class="inline-flex items-center gap-1 rounded-sm px-1.5 py-0.5 text-[11px] font-medium text-muted-foreground transition-colors hover:bg-card hover:text-foreground"
                  :aria-expanded="objectsExpanded"
                  @click="toggleObjectsExpanded"
                >
                  <span>{{ objectsExpanded ? "收起明细" : "查看明细" }}</span>
                  <ChevronDown
                    class="size-3 transition-transform duration-150 motion-reduce:transition-none"
                    :class="{ 'rotate-180': objectsExpanded }"
                    aria-hidden="true"
                  />
                </button>
              </div>

              <div
                class="flex flex-wrap items-center gap-1.5"
                role="group"
                aria-label="变更对象分类摘要"
              >
                <button
                  v-for="group in groupedChangedObjects"
                  :key="group.kind"
                  type="button"
                  :title="`${group.kind}：${group.description}`"
                  :aria-pressed="objectsExpanded && selectedObjectKind === group.kind"
                  class="inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px] transition-colors"
                  :class="[
                    CATEGORY_CHIP_CLASS[group.category],
                    objectsExpanded && selectedObjectKind === group.kind
                      ? 'ring-1 ring-primary ring-offset-1 ring-offset-background'
                      : 'hover:opacity-85',
                  ]"
                  @click="toggleObjectGroupChip(group.kind)"
                >
                  <span class="font-medium">{{ group.label }}</span>
                  <span class="font-mono text-[10px] tabular-nums opacity-80"
                    >×{{ group.count }}</span
                  >
                </button>
              </div>

              <CollapsibleContent>
                <div
                  class="mt-1 grid max-h-44 gap-1.5 overflow-y-auto pr-0.5 [scrollbar-gutter:stable]"
                >
                  <div
                    v-for="group in visibleObjectGroups"
                    :key="group.kind"
                    class="grid gap-1 rounded-sm border border-foreground/[0.07] bg-card p-2 text-[11px]"
                  >
                    <div class="flex flex-wrap items-center justify-between gap-1.5">
                      <div class="flex flex-wrap items-center gap-1.5">
                        <span class="font-medium text-foreground">{{ group.label }}</span>
                        <span
                          class="rounded bg-muted px-1 py-0.5 font-mono text-[10px] text-muted-foreground"
                        >
                          {{ group.kind }}
                        </span>
                      </div>
                      <span class="font-mono text-[10px] tabular-nums text-muted-foreground">
                        {{ group.count }} 个
                      </span>
                    </div>
                    <p class="text-[10px] leading-relaxed text-muted-foreground">
                      {{ group.description }}
                    </p>
                    <div class="flex flex-wrap gap-1 pt-0.5">
                      <span
                        v-for="objRef in group.objRefs"
                        :key="objRef"
                        class="rounded-[4px] border border-foreground/[0.08] bg-background px-1.5 py-0.5 font-mono text-[10px] tabular-nums text-foreground/85"
                      >
                        {{ objRef }}
                      </span>
                    </div>
                  </div>
                </div>
              </CollapsibleContent>
            </Collapsible>

            <RevisionStream
              v-if="active"
              :bytes="bytes"
              :revisions="layers.revisions"
              :selected-layer="selectedLayer"
            />
          </TabsContent>
        </TabsRoot>
      </section>

      <div v-if="ocgError" class="space-y-2 text-[12px] text-destructive" role="alert">
        <p>{{ ocgError }}</p>
        <Button type="button" variant="outline" size="xs" @click="emit('retry-ocg')">
          <RefreshCw class="size-3" />
          重试解析 OCG 图层
        </Button>
      </div>
      <section
        v-else-if="ocgLayers.length > 0"
        class="grid shrink-0 gap-2 border-t border-foreground/[0.08] pt-3"
        aria-label="OCG 可选内容图层"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <h3 class="text-[12px] font-semibold tracking-[-0.01em] text-foreground">
            OCG 可选内容图层（实时切换预览）
          </h3>
          <Button
            v-if="ocgVisibility.size > 0"
            type="button"
            variant="ghost"
            size="xs"
            @click="emit('reset-ocg')"
          >
            <RotateCcw class="size-3" />
            恢复默认
          </Button>
        </div>

        <ul class="grid max-h-36 gap-1.5 overflow-y-auto pr-0.5">
          <li
            v-for="ocg in ocgLayers"
            :key="ocg.id"
            class="flex flex-wrap items-center justify-between gap-2 rounded-sm border border-foreground/[0.08] bg-background px-2.5 py-2 text-[12px]"
          >
            <label class="flex min-w-0 flex-1 cursor-pointer items-center gap-2">
              <input
                type="checkbox"
                class="size-3.5 accent-primary"
                :checked="isOcgVisible(ocg)"
                :disabled="ocg.locked"
                @change="emit('toggle-ocg', ocg)"
              />
              <span class="truncate font-medium text-foreground">{{ ocg.name }}</span>
              <span class="font-mono text-[10px] text-muted-foreground">{{ ocg.id }}</span>
              <span v-if="ocg.locked" class="text-[10px] text-amber-700 dark:text-amber-300">
                已锁定
              </span>
            </label>

            <div class="flex shrink-0 items-center gap-1">
              <Button type="button" variant="outline" size="xs" @click="emit('solo-ocg', ocg)">
                <component :is="isOcgVisible(ocg) ? Eye : EyeOff" class="size-3" />
                仅看此层
              </Button>
            </div>
          </li>
        </ul>
      </section>
    </div>
  </section>
</template>
