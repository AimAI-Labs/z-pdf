<script setup lang="ts">
import {
  AlertTriangle,
  ChevronLeft,
  ChevronRight,
  Code2,
  FileCode2,
  RefreshCw,
  Search,
  X,
} from "@lucide/vue";
import { computed, ref, useTemplateRef, watch } from "vue";
import CodeViewer from "@/components/ui/CodeViewer.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { formatBytes } from "@/lib/format";
import type { CosEntry, PdfCosNodeResult, PdfCosRootResult } from "../api";
import { parseCosObjRef } from "../composables/usePdfDiagnostics";
import CosEntryRow from "./CosEntryRow.vue";

const OBJECTS_PER_PAGE = 100;

const TYPE_LABELS: Record<string, string> = {
  DICTIONARY: "字典",
  STREAM: "流",
  ARRAY: "数组",
  STRING: "字符串",
  NUMBER: "数值",
  NAME: "名称",
  BOOLEAN: "布尔",
  LITERAL: "字面量",
  NULL: "空",
};

const props = defineProps<{
  root?: PdfCosRootResult;
  loading: boolean;
  error: string;
  nodes: ReadonlyMap<string, PdfCosNodeResult>;
  loadingRefs: ReadonlySet<string>;
  errors: ReadonlyMap<string, string>;
  activeTarget: { objNum: number; genNum: number; token: number } | null;
}>();

const emit = defineEmits<{
  retry: [];
  "load-node": [objNum: number, genNum: number, includeStream: boolean];
  "focus-ref": [rawRef: string];
  "locate-raw-ref": [objRef: string];
}>();

const treeScroll = useTemplateRef<HTMLDivElement>("treeScroll");
const searchInput = ref("");
const viewMode = ref<"all" | "trailer" | "node">("all");
const typeFilter = ref<string>("ALL");
const objectPage = ref(1);
const focusedRefKey = ref<string | null>(null);
const streamPreviewNode = ref<PdfCosNodeResult | null>(null);

const allObjects = computed(() => props.root?.objects ?? []);
const parsedJumpTarget = computed(() => parseCosObjRef(searchInput.value));
const normalizedKeyword = computed(() => searchInput.value.trim().toLowerCase());

const roleMap = computed(() => {
  const map = new Map<string, string>();
  const root = props.root;
  if (!root) return map;
  if (root.catalogObjNum !== null) {
    map.set(`${root.catalogObjNum} ${root.catalogGenNum ?? 0} R`, "Catalog");
  }
  if (root.infoObjNum !== null) {
    map.set(`${root.infoObjNum} ${root.infoGenNum ?? 0} R`, "Info");
  }
  for (const page of root.pages) {
    if (!map.has(page.objRef)) {
      map.set(page.objRef, `第 ${page.pageNumber} 页`);
    }
  }
  return map;
});

const typeFilterOptions = computed(() => {
  const counts = new Map<string, number>();
  for (const item of allObjects.value) {
    counts.set(item.type, (counts.get(item.type) ?? 0) + 1);
  }
  const orderedKeys = Object.keys(TYPE_LABELS);
  for (const key of counts.keys()) {
    if (!orderedKeys.includes(key)) orderedKeys.push(key);
  }
  return orderedKeys
    .filter((type) => (counts.get(type) ?? 0) > 0 || typeFilter.value === type)
    .map((type) => ({
      type,
      label: TYPE_LABELS[type] ?? type,
      count: counts.get(type) ?? 0,
    }));
});

const filteredObjects = computed(() => {
  const filter = typeFilter.value;
  const kw = normalizedKeyword.value;
  const roles = roleMap.value;
  return allObjects.value.filter((item) => {
    if (filter !== "ALL" && item.type !== filter) return false;
    if (!kw) return true;
    if (item.objRef.toLowerCase().includes(kw)) return true;
    if (String(item.objNum).includes(kw)) return true;
    if (item.type.toLowerCase().includes(kw)) return true;
    if (item.summary.toLowerCase().includes(kw)) return true;
    const role = roles.get(item.objRef);
    return role ? role.toLowerCase().includes(kw) : false;
  });
});

const objectPageCount = computed(() =>
  Math.max(1, Math.ceil(filteredObjects.value.length / OBJECTS_PER_PAGE)),
);

const displayedObjectRange = computed(() => {
  if (filteredObjects.value.length === 0) return { start: 0, end: 0 };
  const start = (objectPage.value - 1) * OBJECTS_PER_PAGE;
  const end = Math.min(start + OBJECTS_PER_PAGE, filteredObjects.value.length);
  return { start: start + 1, end };
});

const displayedObjectRows = computed(() => {
  const start = (objectPage.value - 1) * OBJECTS_PER_PAGE;
  const roles = roleMap.value;
  return filteredObjects.value.slice(start, start + OBJECTS_PER_PAGE).map((item) => {
    const canInspectNode = item.expandable || item.type === "STREAM";
    const entry: CosEntry = {
      key: item.objRef,
      valueType: item.type,
      summary: item.summary,
      refObjNum: canInspectNode ? item.objNum : null,
      refGenNum: canInspectNode ? item.genNum : null,
      refLabel: canInspectNode ? item.objRef : null,
      inlineEntries: [],
    };
    return {
      item,
      entry,
      roleTag: roles.get(item.objRef),
    };
  });
});

const focusedNode = computed(() =>
  focusedRefKey.value ? props.nodes.get(focusedRefKey.value) : undefined,
);
const focusedLoading = computed(() =>
  focusedRefKey.value ? props.loadingRefs.has(focusedRefKey.value) : false,
);
const focusedError = computed(() =>
  focusedRefKey.value ? props.errors.get(focusedRefKey.value) : undefined,
);
const focusedPage = computed(() =>
  viewMode.value === "node"
    ? props.root?.pages.find((page) => page.objRef === focusedRefKey.value)
    : undefined,
);

watch(
  () => props.activeTarget,
  (target) => {
    if (!target) return;
    focusedRefKey.value = `${target.objNum} ${target.genNum} R`;
    viewMode.value = "node";
  },
  { immediate: true },
);

watch(
  () => props.root?.sha256,
  () => {
    searchInput.value = "";
    typeFilter.value = "ALL";
    objectPage.value = 1;
    streamPreviewNode.value = null;
    if (!props.activeTarget) {
      viewMode.value = "all";
      focusedRefKey.value = null;
    }
  },
);

watch([searchInput, typeFilter, () => props.root?.sha256], () => {
  objectPage.value = 1;
});

watch(objectPageCount, (count) => {
  if (objectPage.value > count) {
    objectPage.value = count;
  }
});

watch(
  objectPage,
  () => {
    if (treeScroll.value) {
      treeScroll.value.scrollTop = 0;
    }
  },
  { flush: "post" },
);

function jumpToObj(objNum: number | null, genNum = 0) {
  if (objNum === null || objNum < 1) return;
  const refStr = `${objNum} ${genNum} R`;
  focusedRefKey.value = refStr;
  viewMode.value = "node";
  emit("load-node", objNum, genNum, false);
}

function handleJumpSubmit() {
  const parsed = parsedJumpTarget.value;
  if (parsed) {
    jumpToObj(parsed.objNum, parsed.genNum);
    return;
  }
  if (viewMode.value !== "all") {
    viewMode.value = "all";
  }
}

function handlePageSelect(value: string) {
  const parsed = parseCosObjRef(value);
  if (parsed) jumpToObj(parsed.objNum, parsed.genNum);
}

async function handleInspectStream(objNum: number, genNum: number) {
  const key = `${objNum} ${genNum} R`;
  emit("load-node", objNum, genNum, true);
  const existing = props.nodes.get(key);
  if (existing?.stream) {
    streamPreviewNode.value = existing;
    return;
  }
  streamPreviewNode.value = {
    sha256: props.root?.sha256 ?? "",
    objNum,
    genNum,
    objRef: key,
    type: "STREAM",
    summary: "加载中…",
    entries: [],
    stream: null,
  };
}

watch(
  () => (streamPreviewNode.value ? props.nodes.get(streamPreviewNode.value.objRef) : undefined),
  (updated) => {
    if (updated?.stream) {
      streamPreviewNode.value = updated;
    }
  },
);
</script>

<template>
  <div class="flex min-h-0 min-w-0 flex-1 flex-col gap-2.5">
    <p
      v-if="loading && !root"
      class="rounded-[11px] border border-foreground/[0.08] bg-background/70 px-3.5 py-6 text-center text-[12px] text-muted-foreground"
      role="status"
    >
      正在加载 PDF COS 对象索引与 Trailer…
    </p>

    <div
      v-else-if="error && !root"
      class="space-y-2.5 rounded-[11px] border border-destructive/25 bg-destructive/[0.05] px-3.5 py-3 text-[12px] text-destructive"
      role="alert"
    >
      <p>{{ error }}</p>
      <Button type="button" variant="outline" size="xs" @click="emit('retry')">
        <RefreshCw class="size-3" />
        重试加载
      </Button>
    </div>

    <template v-else-if="root">
      <div
        class="grid shrink-0 gap-2.5 rounded-[11px] border border-foreground/[0.08] bg-background/80 p-3"
      >
        <div class="flex flex-wrap items-center justify-between gap-2 text-[11px]">
          <div class="flex items-center gap-1.5">
            <StatusBadge>{{ root.xrefType }}</StatusBadge>
            <span class="font-mono tabular-nums text-muted-foreground">
              <template v-if="root.objectsTruncated">
                已列出前 {{ root.objects.length.toLocaleString() }} / 约
                {{ root.objectCount.toLocaleString() }} 对象
              </template>
              <template v-else>共 {{ root.objectCount.toLocaleString() }} 对象</template>
            </span>
          </div>
          <div class="flex flex-wrap items-center gap-1">
            <Button
              type="button"
              size="xs"
              :variant="viewMode === 'all' ? 'default' : 'outline'"
              @click="viewMode = 'all'"
            >
              全部对象
            </Button>
            <Button
              type="button"
              size="xs"
              :variant="viewMode === 'trailer' ? 'default' : 'outline'"
              @click="viewMode = 'trailer'"
            >
              Trailer
            </Button>
            <Button
              v-if="root.catalogObjNum"
              type="button"
              size="xs"
              :variant="
                viewMode === 'node' &&
                focusedRefKey === `${root.catalogObjNum} ${root.catalogGenNum ?? 0} R`
                  ? 'default'
                  : 'outline'
              "
              @click="jumpToObj(root.catalogObjNum, root.catalogGenNum ?? 0)"
            >
              Catalog ({{ root.catalogObjNum }})
            </Button>
            <Button
              v-if="root.infoObjNum"
              type="button"
              size="xs"
              :variant="
                viewMode === 'node' &&
                focusedRefKey === `${root.infoObjNum} ${root.infoGenNum ?? 0} R`
                  ? 'default'
                  : 'outline'
              "
              @click="jumpToObj(root.infoObjNum, root.infoGenNum ?? 0)"
            >
              Info ({{ root.infoObjNum }})
            </Button>
          </div>
        </div>

        <form class="flex flex-wrap items-center gap-1.5" @submit.prevent="handleJumpSubmit">
          <label class="relative min-w-[130px] flex-1">
            <Search
              class="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-muted-foreground"
            />
            <input
              v-model="searchInput"
              type="text"
              placeholder="筛选对象或输入对象号如 12 0 R…"
              class="h-8 w-full rounded-sm border border-input bg-card pl-8 font-mono text-[11px] text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-none"
              :class="searchInput ? 'pr-7' : 'pr-2.5'"
            />
            <button
              v-if="searchInput"
              type="button"
              class="absolute right-1.5 top-1/2 inline-flex size-5 -translate-y-1/2 items-center justify-center rounded-sm text-muted-foreground transition-colors hover:bg-muted hover:text-foreground"
              aria-label="清空筛选"
              @click="searchInput = ''"
            >
              <X class="size-3" />
            </button>
          </label>
          <Button type="submit" variant="outline" size="xs" :disabled="!parsedJumpTarget">
            跳转
          </Button>
          <Select
            v-if="root.pages.length > 0"
            :model-value="focusedPage?.objRef ?? ''"
            @update:model-value="handlePageSelect"
          >
            <SelectTrigger
              aria-label="跳转到页面对象"
              class="min-h-9 w-40 max-w-full cursor-pointer rounded-full border-border bg-secondary px-3 text-sm hover:bg-accent/60 active:scale-95 data-[state=open]:border-ring data-placeholder:text-secondary-foreground motion-reduce:active:scale-100 pointer-coarse:min-h-11"
            >
              <SelectValue placeholder="页面对象…" />
            </SelectTrigger>
            <SelectContent
              align="end"
              :side-offset="6"
              :collision-padding="8"
              class="max-h-[min(18rem,var(--reka-select-content-available-height))] w-56 max-w-(--reka-select-content-available-width) bg-popover! shadow-none! motion-reduce:animate-none"
            >
              <SelectItem
                v-for="page in root.pages"
                :key="page.pageNumber"
                :value="page.objRef"
                class="min-h-9 cursor-pointer rounded-sm text-sm tabular-nums data-[state=checked]:font-semibold data-[state=checked]:text-primary data-highlighted:bg-primary/10 data-highlighted:text-primary dark:data-[state=checked]:text-primary-focus dark:data-highlighted:text-primary-focus pointer-coarse:min-h-11"
              >
                第 {{ page.pageNumber }} 页
                <span class="ml-1.5 font-mono text-xs opacity-80">({{ page.objRef }})</span>
              </SelectItem>
            </SelectContent>
          </Select>
        </form>
      </div>

      <div
        ref="treeScroll"
        class="min-h-0 flex-1 overflow-y-auto overscroll-contain rounded-[11px] border border-foreground/[0.08] bg-background/85 p-2.5 [scrollbar-gutter:stable]"
      >
        <template v-if="viewMode === 'all'">
          <div class="grid gap-2">
            <div
              v-if="root.objectsTruncated"
              class="flex items-start gap-2 rounded-md border border-amber-600/25 bg-amber-50/85 px-2.5 py-2 text-[11px] text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/10 dark:text-amber-100"
              role="status"
            >
              <AlertTriangle class="mt-0.5 size-3.5 shrink-0 text-amber-700 dark:text-amber-300" />
              <span>
                文档对象数量超出单次列表上限（20,000 个），仅展示前
                {{ root.objects.length.toLocaleString() }} 个对象；可通过上方输入对象号直接跳转。
              </span>
            </div>

            <div
              v-if="typeFilterOptions.length > 0"
              class="flex flex-wrap items-center gap-1 px-0.5"
              role="group"
              aria-label="对象类型筛选"
            >
              <Button
                type="button"
                size="xs"
                class="rounded-sm"
                :variant="typeFilter === 'ALL' ? 'default' : 'outline'"
                :aria-pressed="typeFilter === 'ALL'"
                @click="typeFilter = 'ALL'"
              >
                全部 {{ allObjects.length.toLocaleString() }}
              </Button>
              <Button
                v-for="opt in typeFilterOptions"
                :key="opt.type"
                type="button"
                size="xs"
                class="rounded-sm tabular-nums"
                :variant="typeFilter === opt.type ? 'default' : 'outline'"
                :aria-pressed="typeFilter === opt.type"
                @click="typeFilter = opt.type"
              >
                {{ opt.label }} {{ opt.count.toLocaleString() }}
              </Button>
            </div>

            <div class="flex flex-wrap items-center justify-between gap-1.5 px-1">
              <p class="text-[11px] tabular-nums text-muted-foreground">
                <template v-if="typeFilter !== 'ALL' || normalizedKeyword">
                  匹配 {{ filteredObjects.length.toLocaleString() }} /
                  {{ allObjects.length.toLocaleString() }} 个对象
                </template>
                <template v-else> 全部 {{ allObjects.length.toLocaleString() }} 个对象 </template>
                <template v-if="objectPageCount > 1 && displayedObjectRange.end > 0">
                  · 第 {{ displayedObjectRange.start }}–{{ displayedObjectRange.end }} 项
                </template>
              </p>

              <nav
                v-if="objectPageCount > 1"
                class="inline-flex items-center gap-1 text-[11px] tabular-nums text-muted-foreground"
                aria-label="COS 对象列表分页"
              >
                <Button
                  type="button"
                  variant="outline"
                  size="xs"
                  aria-label="上一页对象"
                  :disabled="objectPage === 1"
                  @click="objectPage--"
                >
                  <ChevronLeft class="size-3" />
                </Button>
                <span aria-live="polite">{{ objectPage }} / {{ objectPageCount }}</span>
                <Button
                  type="button"
                  variant="outline"
                  size="xs"
                  aria-label="下一页对象"
                  :disabled="objectPage === objectPageCount"
                  @click="objectPage++"
                >
                  <ChevronRight class="size-3" />
                </Button>
              </nav>
            </div>

            <p
              v-if="displayedObjectRows.length === 0"
              class="rounded-md border border-dashed border-input px-3 py-6 text-center text-[12px] text-muted-foreground"
            >
              当前筛选条件下没有匹配的 COS 对象。
            </p>

            <div v-else class="grid">
              <CosEntryRow
                v-for="row in displayedObjectRows"
                :key="row.item.objRef"
                :entry="row.entry"
                :role-tag="row.roleTag"
                :source-obj-ref="row.item.objRef"
                :ancestors="[]"
                :nodes="nodes"
                :loading-refs="loadingRefs"
                :errors="errors"
                @load-node="(n, g, s) => emit('load-node', n, g, s)"
                @inspect-stream="handleInspectStream"
                @locate-raw="emit('locate-raw-ref', $event)"
              />
            </div>
          </div>
        </template>

        <template v-else-if="viewMode === 'trailer'">
          <div
            class="mb-1.5 px-1 text-[11px] font-semibold uppercase tracking-[0.04em] text-muted-foreground"
          >
            Trailer 根字典
          </div>
          <CosEntryRow
            v-for="(entry, idx) in root.trailerEntries"
            :key="`${entry.key}-${idx}`"
            :entry="entry"
            :ancestors="[]"
            :nodes="nodes"
            :loading-refs="loadingRefs"
            :errors="errors"
            @load-node="(n, g, s) => emit('load-node', n, g, s)"
            @inspect-stream="handleInspectStream"
            @locate-raw="emit('locate-raw-ref', $event)"
          />
        </template>

        <template v-else>
          <div
            class="mb-2 flex flex-wrap items-center justify-between gap-2 border-b border-foreground/[0.06] px-1 pb-2"
          >
            <div class="flex items-center gap-1.5 text-[11px]">
              <span class="font-mono font-semibold text-foreground">{{ focusedRefKey }}</span>
              <StatusBadge v-if="focusedNode">{{ focusedNode.type }}</StatusBadge>
            </div>
            <div class="flex flex-wrap items-center gap-1">
              <Button
                v-if="focusedRefKey"
                type="button"
                variant="outline"
                size="xs"
                title="在原始 Content Stream 中定位该对象"
                @click="emit('locate-raw-ref', focusedRefKey)"
              >
                <Code2 class="size-3" />
                原始流
              </Button>
              <Button
                v-if="focusedNode?.type === 'STREAM'"
                type="button"
                variant="outline"
                size="xs"
                @click="handleInspectStream(focusedNode.objNum, focusedNode.genNum)"
              >
                <FileCode2 class="size-3" />
                查看流内容
              </Button>
            </div>
          </div>

          <p
            v-if="focusedLoading && !focusedNode"
            class="py-4 text-center text-[11px] text-muted-foreground"
          >
            正在读取对象 {{ focusedRefKey }}…
          </p>
          <p v-else-if="focusedError" class="px-1 py-2 text-[11px] text-destructive">
            {{ focusedError }}
          </p>
          <template v-else-if="focusedNode">
            <p class="mb-1.5 px-1 font-mono text-[11px] text-muted-foreground break-all">
              {{ focusedNode.summary }}
            </p>
            <CosEntryRow
              v-for="(entry, idx) in focusedNode.entries"
              :key="`${entry.key}-${idx}`"
              :entry="entry"
              :ancestors="[focusedNode.objRef]"
              :nodes="nodes"
              :loading-refs="loadingRefs"
              :errors="errors"
              @load-node="(n, g, s) => emit('load-node', n, g, s)"
              @inspect-stream="handleInspectStream"
              @locate-raw="emit('locate-raw-ref', $event)"
            />
          </template>
        </template>
      </div>

      <div
        v-if="streamPreviewNode"
        class="grid shrink-0 min-w-0 gap-2 rounded-[11px] border border-primary/25 bg-card p-3"
      >
        <div class="flex flex-wrap items-center justify-between gap-2 text-[11px]">
          <div class="flex flex-wrap items-center gap-1.5">
            <span class="font-mono font-semibold text-foreground">
              Stream {{ streamPreviewNode.objRef }}
            </span>
            <template v-if="streamPreviewNode.stream">
              <StatusBadge v-if="streamPreviewNode.stream.binary" tone="warn"
                >二进制/Hex</StatusBadge
              >
              <StatusBadge v-else tone="ok">文本流</StatusBadge>
              <span
                v-if="streamPreviewNode.stream.filter"
                class="font-mono text-[10px] text-muted-foreground"
              >
                {{ streamPreviewNode.stream.filter }}
              </span>
              <span class="font-mono text-[10px] tabular-nums text-muted-foreground">
                {{ formatBytes(streamPreviewNode.stream.compressedBytes) }} →
                {{ formatBytes(streamPreviewNode.stream.decodedBytes) }}
              </span>
            </template>
          </div>
          <button
            type="button"
            class="inline-flex size-6 items-center justify-center rounded-md text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted hover:text-foreground active:scale-[0.95] motion-reduce:active:scale-100"
            aria-label="关闭流预览"
            @click="streamPreviewNode = null"
          >
            <X class="size-3.5" />
          </button>
        </div>

        <p
          v-if="!streamPreviewNode.stream"
          class="py-4 text-center text-[11px] text-muted-foreground"
        >
          正在解码流内容…
        </p>
        <template v-else>
          <p
            v-if="streamPreviewNode.stream.truncated"
            class="text-[10px] text-amber-700 dark:text-amber-300"
          >
            流内容已按安全上限截断预览。
          </p>
          <div class="flex h-52 max-h-[38vh] min-h-0 min-w-0 flex-col">
            <CodeViewer
              :text="streamPreviewNode.stream.content"
              language="plaintext"
              :title="`Stream ${streamPreviewNode.objRef}`"
            />
          </div>
        </template>
      </div>
    </template>
  </div>
</template>
