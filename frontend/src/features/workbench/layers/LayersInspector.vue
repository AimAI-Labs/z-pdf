<script setup lang="ts">
import { ChevronDown, Download, Eye, EyeOff, Layers, RefreshCw, RotateCcw } from "@lucide/vue";
import { ref, watch } from "vue";
import CodePreview from "@/components/ui/CodePreview.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Collapsible, CollapsibleContent } from "@/components/ui/collapsible";
import { formatBytes } from "@/lib/format";
import type { PdfLayersResult, PdfOcgLayer, PdfRevisionLayer, RevisionLayerKind } from "../api";

const props = defineProps<{
  layers?: PdfLayersResult;
  loading: boolean;
  error: string;
  activeRevision: number | null;
  ocgVisibility: ReadonlyMap<string, boolean>;
  active: boolean;
}>();

const emit = defineEmits<{
  retry: [];
  "select-revision": [revision: number | null];
  "download-revision": [layer: PdfRevisionLayer];
  "toggle-ocg": [layer: PdfOcgLayer];
  "solo-ocg": [layer: PdfOcgLayer];
  "reset-ocg": [];
}>();

const expandedRevisions = ref<Set<number>>(new Set());

watch(
  () => props.layers?.sha256,
  () => {
    expandedRevisions.value = new Set();
  },
);

function toggleDetails(revision: number) {
  const next = new Set(expandedRevisions.value);
  if (next.has(revision)) next.delete(revision);
  else next.add(revision);
  expandedRevisions.value = next;
}

const KIND_BADGE_TONE: Record<RevisionLayerKind, "ok" | "warn" | undefined> = {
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
      class="min-h-0 flex-1 space-y-3.5 overflow-y-auto overscroll-contain pr-0.5 [scrollbar-gutter:stable]"
    >
      <div
        class="flex flex-wrap items-center justify-between gap-2 rounded-md border border-foreground/[0.08] bg-background px-3 py-2.5 text-[12px]"
      >
        <div class="flex items-center gap-1.5 font-medium text-foreground">
          <Layers class="size-3.5 text-primary" />
          <span>共 {{ layers.revisionCount }} 个修订层</span>
          <span v-if="layers.ocgLayers.length > 0" class="text-muted-foreground">
            · {{ layers.ocgLayers.length }} 个 OCG 图层
          </span>
        </div>
        <div class="flex items-center gap-2 text-[11px] tabular-nums text-muted-foreground">
          <span>总计 {{ formatBytes(layers.totalBytes) }}</span>
          <Button
            v-if="activeRevision !== null"
            type="button"
            variant="secondary"
            size="xs"
            @click="emit('select-revision', null)"
          >
            <RotateCcw class="size-3" />
            返回完整文档
          </Button>
        </div>
      </div>

      <section class="grid gap-2" aria-label="增量修订层">
        <h3 class="text-[12px] font-semibold tracking-[-0.01em] text-foreground">
          增量修订层（按保存/签章顺序）
        </h3>

        <ol class="grid gap-2">
          <li
            v-for="layer in layers.revisions"
            :key="layer.revision"
            class="grid gap-2 rounded-md border p-3 text-[12px] transition-colors"
            :class="
              activeRevision === layer.revision
                ? 'border-primary/50 bg-primary/[0.05]'
                : 'border-foreground/[0.08] bg-background'
            "
          >
            <div class="flex flex-wrap items-center justify-between gap-1.5">
              <div class="flex flex-wrap items-center gap-1.5">
                <span class="font-mono text-[11px] font-semibold text-muted-foreground">
                  L{{ layer.revision }}
                </span>
                <StatusBadge :tone="KIND_BADGE_TONE[layer.kind]">
                  {{ layer.label }}
                </StatusBadge>
              </div>
              <span class="font-mono text-[10px] tabular-nums text-muted-foreground">
                +{{ formatBytes(layer.deltaBytes) }} / {{ formatBytes(layer.cumulativeBytes) }}
              </span>
            </div>

            <p class="text-[11px] leading-relaxed text-muted-foreground">
              {{ layer.summary }}
            </p>

            <div
              class="flex flex-wrap gap-x-2.5 gap-y-0.5 font-mono text-[10px] tabular-nums text-muted-foreground"
            >
              <span>{{ layer.pageCount }} 页</span>
              <span v-if="layer.pdfVersion">PDF {{ layer.pdfVersion }}</span>
              <span v-if="layer.xrefType">
                {{ XREF_LABELS[layer.xrefType] ?? layer.xrefType }}
              </span>
              <span
                >偏移 {{ layer.byteStart.toLocaleString() }}..{{
                  layer.byteEnd.toLocaleString()
                }}</span
              >
              <span>变更对象 {{ layer.changedObjectCount }}</span>
            </div>

            <ul v-if="layer.addedSignatures.length > 0" class="grid gap-1">
              <li
                v-for="(sig, sIdx) in layer.addedSignatures"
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

            <div class="flex flex-wrap items-center gap-1.5 pt-0.5">
              <Button
                v-if="layer.extractable"
                type="button"
                size="xs"
                :variant="activeRevision === layer.revision ? 'default' : 'outline'"
                @click="
                  emit('select-revision', activeRevision === layer.revision ? null : layer.revision)
                "
              >
                <Eye class="size-3" />
                {{ activeRevision === layer.revision ? "退出预览" : "拆分预览此层" }}
              </Button>
              <Button
                v-if="layer.extractable"
                type="button"
                variant="outline"
                size="xs"
                @click="emit('download-revision', layer)"
              >
                <Download class="size-3" />
                下载此层
              </Button>
              <Button
                type="button"
                variant="ghost"
                size="xs"
                @click="toggleDetails(layer.revision)"
              >
                <ChevronDown
                  class="size-3 transition-transform duration-200 motion-reduce:transition-none"
                  :class="{ 'rotate-180': expandedRevisions.has(layer.revision) }"
                />
                {{ expandedRevisions.has(layer.revision) ? "收起增量详情" : "查看增量详情" }}
              </Button>
            </div>

            <Collapsible :open="expandedRevisions.has(layer.revision)">
              <CollapsibleContent>
                <div class="mt-1 grid gap-2 border-t border-foreground/[0.07] pt-2">
                  <div v-if="layer.changedObjects.length > 0" class="grid gap-1">
                    <span class="text-[11px] font-medium text-foreground">
                      本层新增/覆盖对象（前 {{ layer.changedObjects.length }} /
                      {{ layer.changedObjectCount }} 个）
                    </span>
                    <div class="flex flex-wrap gap-1">
                      <span
                        v-for="obj in layer.changedObjects"
                        :key="obj.objRef"
                        class="rounded-[4px] border border-foreground/[0.08] bg-card px-1.5 py-0.5 font-mono text-[10px] text-muted-foreground"
                      >
                        {{ obj.objRef }} ({{ obj.kind }})
                      </span>
                    </div>
                  </div>

                  <div v-if="layer.deltaPreview" class="flex h-56 min-w-0 flex-col gap-2">
                    <CodePreview
                      v-if="active && expandedRevisions.has(layer.revision)"
                      :text="layer.deltaPreview"
                      :title="`L${layer.revision} 增量原始片段`"
                      language="plaintext"
                    />
                  </div>
                </div>
              </CollapsibleContent>
            </Collapsible>
          </li>
        </ol>
      </section>

      <section
        v-if="layers.ocgLayers.length > 0"
        class="grid gap-2 border-t border-foreground/[0.08] pt-3"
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

        <ul class="grid gap-1.5">
          <li
            v-for="ocg in layers.ocgLayers"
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
