<script setup lang="ts">
import {
  ChevronDown,
  Copy,
  Download,
  Eye,
  EyeOff,
  History,
  RefreshCw,
  RotateCcw,
} from "@lucide/vue";
import { computed, ref, watch } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Collapsible, CollapsibleContent } from "@/components/ui/collapsible";
import { formatBytes } from "@/lib/format";
import type { PdfLayersResult, PdfOcgLayer, PdfRevisionLayer, RevisionLayerKind } from "../api";
import RevisionStream from "./RevisionStream.vue";
import { revisionSlotClass } from "./revisionColors";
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
  "copy-revision-base64": [layer: PdfRevisionLayer];
  "toggle-ocg": [layer: PdfOcgLayer];
  "solo-ocg": [layer: PdfOcgLayer];
  "reset-ocg": [];
  "retry-ocg": [];
}>();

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
    selectedRevision.value = revisions.at(-1)?.revision ?? null;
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

function showNodeLabel(idx: number): boolean {
  const revisions = props.layers?.revisions ?? [];
  return (
    revisions.length <= 8 ||
    idx === 0 ||
    idx === revisions.length - 1 ||
    revisions[idx]?.revision === selectedLayer.value?.revision
  );
}

function selectLayerByRevision(revision: number) {
  const target = props.layers?.revisions.find((item) => item.revision === revision);
  if (!target) return;
  selectedRevision.value = target.revision;
  if (target.extractable && !props.busy) {
    emit("select-revision", target.revision);
  }
}

function deltaSharePercent(layer: PdfRevisionLayer): number {
  const total = props.layers?.totalBytes ?? 0;
  if (total <= 0) return 0;
  return Math.max(2, Math.min(100, Math.round((layer.deltaBytes / total) * 100)));
}

watch(selectedRevision, () => {
  objectsExpanded.value = false;
  selectedObjectKind.value = null;
});

const KIND_BADGE_TONE: Record<RevisionLayerKind, "ok" | "warn" | undefined> = {
  BASELINE: "warn",
  ORIGINAL: undefined,
  SIGNATURE: "ok",
  DSS_LTV: "ok",
  FORM_EDIT: "warn",
  CONTENT_UPDATE: "warn",
  INCREMENTAL_UPDATE: undefined,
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
      <section class="flex min-w-0 flex-[1_0_auto] flex-col gap-2" aria-label="增量修订层">
        <div class="flex shrink-0 flex-wrap items-center justify-between gap-2">
          <h3
            class="text-[12px] font-semibold tracking-[-0.01em] text-foreground"
            :title="`已分析 ${layers.revisionCount} 个修订层 · 总计 ${formatBytes(layers.totalBytes)}`"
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

        <p v-if="layers.historyTruncated" role="status" class="text-xs text-muted-foreground">
          仅显示从文件末尾连续解析的
          {{ layers.revisionCount }} 层，编号从可用历史起点开始。更早的修订已截断或无法读取。
        </p>
        <div v-if="selectedLayer" class="flex min-h-0 min-w-0 flex-1 flex-col gap-2">
          <div
            v-if="layers.revisions.length > 1"
            class="grid gap-2 rounded-[11px] border border-foreground/[0.08] bg-card/85 p-3"
            :class="revisionSlotClass(selectedLayer.revision)"
            role="group"
            aria-label="修订层时间轴"
          >
            <div class="flex flex-wrap items-center justify-between gap-2 text-[11px]">
              <span
                class="inline-flex items-center gap-1.5 font-semibold tracking-[-0.01em] text-foreground"
              >
                <History
                  class="size-3 text-[var(--zpdf-rev-accent)] transition-colors duration-200 motion-reduce:transition-none"
                  aria-hidden="true"
                />
                时间轴 · Rev {{ selectedLayer.revision }}/{{ layers.revisionCount }}
              </span>
              <span class="font-mono text-[10px] tabular-nums text-muted-foreground">
                +{{ formatBytes(selectedLayer.deltaBytes) }} ({{
                  deltaSharePercent(selectedLayer)
                }}%) · {{ selectedLayer.label }}
              </span>
            </div>

            <div
              class="grid"
              :style="{ gridTemplateColumns: `repeat(${layers.revisions.length}, minmax(0, 1fr))` }"
            >
              <button
                v-for="(layer, idx) in layers.revisions"
                :key="layer.revision"
                type="button"
                :disabled="busy"
                :aria-pressed="selectedLayer.revision === layer.revision"
                :aria-label="`第 ${layer.revision} 层：${layer.label}`"
                :title="`Rev ${layer.revision} (${layer.label})：+${formatBytes(layer.deltaBytes)}`"
                class="group/revision flex min-w-0 flex-col items-center gap-2 rounded focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none"
                :class="revisionSlotClass(layer.revision)"
                @click="selectLayerByRevision(layer.revision)"
              >
                <span
                  aria-hidden="true"
                  class="h-1.5 w-full border-r border-background/80 bg-[var(--zpdf-rev-accent)] transition-opacity group-first/revision:rounded-l-full group-last/revision:rounded-r-full group-last/revision:border-r-0 motion-reduce:transition-none"
                  :class="{
                    'opacity-45 group-hover/revision:opacity-80':
                      selectedLayer.revision !== layer.revision,
                  }"
                />
                <span
                  class="inline-flex h-4 items-center gap-1 rounded px-1 font-mono text-[10px] tabular-nums transition-colors motion-reduce:transition-none"
                  :class="
                    selectedLayer.revision === layer.revision
                      ? 'zpdf-rev-tick-active font-semibold'
                      : 'text-muted-foreground group-hover/revision:bg-foreground/[0.05] group-hover/revision:text-foreground'
                  "
                >
                  <span
                    class="size-1.5 shrink-0 rounded-full bg-[var(--zpdf-rev-accent)]"
                    aria-hidden="true"
                  />
                  <template v-if="showNodeLabel(idx)">R{{ layer.revision }}</template>
                </span>
              </button>
            </div>
          </div>

          <div
            class="flex min-h-0 min-w-0 flex-1 flex-col gap-2 rounded-[11px] border p-3 text-[12px] outline-none transition-colors"
            :class="[
              revisionSlotClass(selectedLayer.revision),
              activeRevision === selectedLayer.revision
                ? 'zpdf-rev-card-active'
                : 'border-foreground/[0.08] bg-background',
            ]"
          >
            <div class="flex shrink-0 flex-wrap items-center justify-between gap-2">
              <div class="flex flex-wrap items-center gap-1.5">
                <span
                  class="size-2 shrink-0 rounded-full bg-[var(--zpdf-rev-accent)]"
                  aria-hidden="true"
                />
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
                <Button
                  type="button"
                  variant="outline"
                  size="xs"
                  @click="emit('copy-revision-base64', selectedLayer)"
                >
                  <Copy class="size-3" />
                  复制 Base64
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
                <span class="font-semibold break-all">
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
                <span class="text-[11px] font-semibold text-foreground">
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
                  class="inline-flex items-center gap-1 rounded-sm px-1.5 py-0.5 text-[11px] font-semibold text-muted-foreground transition-colors hover:bg-card hover:text-foreground"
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
                  <span class="font-semibold">{{ group.label }}</span>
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
                        <span class="font-semibold text-foreground">{{ group.label }}</span>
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
              @select-layer="selectLayerByRevision"
            />
          </div>
        </div>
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
              <span class="truncate font-semibold text-foreground">{{ ocg.name }}</span>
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
