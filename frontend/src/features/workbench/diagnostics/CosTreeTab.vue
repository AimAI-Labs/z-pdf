<script setup lang="ts">
import { FileCode2, RefreshCw, Search, X } from "@lucide/vue";
import { computed, ref, watch } from "vue";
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
import type { PdfCosNodeResult, PdfCosRootResult } from "../api";
import { parseCosObjRef } from "../composables/usePdfDiagnostics";
import CosEntryRow from "./CosEntryRow.vue";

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
}>();

const searchInput = ref("");
const viewMode = ref<"trailer" | "node">("trailer");
const focusedRefKey = ref<string | null>(null);
const streamPreviewNode = ref<PdfCosNodeResult | null>(null);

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
    searchInput.value = `${target.objNum} ${target.genNum} R`;
  },
  { immediate: true },
);

function jumpToObj(objNum: number | null, genNum = 0) {
  if (objNum === null || objNum < 1) return;
  const refStr = `${objNum} ${genNum} R`;
  focusedRefKey.value = refStr;
  viewMode.value = "node";
  emit("load-node", objNum, genNum, false);
}

function handleJumpSubmit() {
  const parsed = parseCosObjRef(searchInput.value);
  if (!parsed) return;
  jumpToObj(parsed.objNum, parsed.genNum);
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
  <div class="grid gap-3">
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
      <div class="grid gap-2.5 rounded-[11px] border border-foreground/[0.08] bg-background/80 p-3">
        <div class="flex flex-wrap items-center justify-between gap-2 text-[11px]">
          <div class="flex items-center gap-1.5">
            <StatusBadge>{{ root.xrefType }}</StatusBadge>
            <span class="font-mono tabular-nums text-muted-foreground">
              共 {{ root.objectCount }} 对象
            </span>
          </div>
          <div class="flex flex-wrap items-center gap-1">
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
              placeholder="输入对象号如 12 或 12 0 R…"
              class="h-8 w-full rounded-sm border border-input bg-card pl-8 pr-2.5 font-mono text-[11px] text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-none"
            />
          </label>
          <Button type="submit" variant="outline" size="xs">跳转</Button>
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
        v-if="viewMode === 'trailer'"
        class="rounded-[11px] border border-foreground/[0.08] bg-background/85 p-2.5"
      >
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
        />
      </div>

      <div v-else class="rounded-[11px] border border-foreground/[0.08] bg-background/85 p-2.5">
        <div
          class="mb-2 flex flex-wrap items-center justify-between gap-2 border-b border-foreground/[0.06] px-1 pb-2"
        >
          <div class="flex items-center gap-1.5 text-[11px]">
            <span class="font-mono font-semibold text-foreground">{{ focusedRefKey }}</span>
            <StatusBadge v-if="focusedNode">{{ focusedNode.type }}</StatusBadge>
          </div>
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
          />
        </template>
      </div>

      <div
        v-if="streamPreviewNode"
        class="grid gap-2 rounded-[11px] border border-primary/25 bg-card p-3"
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
          <div class="h-64 overflow-hidden rounded-sm border border-foreground/[0.08]">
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
