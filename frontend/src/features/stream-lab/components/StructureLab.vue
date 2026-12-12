<script setup lang="ts">
import { ChevronLeft, ChevronRight, GitBranch, Pause, Play, RotateCcw } from "@lucide/vue";
import { computed, onBeforeUnmount, ref, useTemplateRef, watch } from "vue";
import { Button } from "@/components/ui/button";
import { DICT_KEY_COMMENTS } from "@/features/workbench/pdfStreamSyntax";
import {
  buildPdfStructureDocument,
  type PdfPhysicalSegment,
  type StructureMode,
} from "../engine/pdfStructureModel";
import CosTopologyGraph from "./CosTopologyGraph.vue";
import StructureSourceMonaco from "./StructureSourceMonaco.vue";

const mode = ref<StructureMode>("incremental");
const doc = computed(() => buildPdfStructureDocument(mode.value));

const selectedSegmentId = ref<string>("eof-2");
const activeTraceIndex = ref<number>(0);
const playing = ref(false);

let timer: ReturnType<typeof setInterval> | null = null;

function stopPlayback() {
  if (timer) {
    clearInterval(timer);
    timer = null;
  }
  playing.value = false;
}

onBeforeUnmount(() => {
  stopPlayback();
});

const activeTrace = computed(() => doc.value.traceSteps[activeTraceIndex.value]);

const selectedSegment = computed<PdfPhysicalSegment | undefined>(() =>
  doc.value.segments.find((s) => s.id === selectedSegmentId.value),
);

const barTrack = useTemplateRef<HTMLDivElement>("barTrack");

watch(
  selectedSegmentId,
  (id) => {
    const track = barTrack.value;
    if (!track || track.scrollWidth <= track.clientWidth) return;
    const target = track.querySelector<HTMLElement>(`button[data-segment-id="${CSS.escape(id)}"]`);
    if (!target) return;
    const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    target.scrollIntoView({
      behavior: reducedMotion ? "auto" : "smooth",
      block: "nearest",
      inline: "nearest",
    });
  },
  { flush: "post" },
);

watch(
  mode,
  () => {
    stopPlayback();
    activeTraceIndex.value = 0;
    const firstTrace = doc.value.traceSteps[0];
    if (firstTrace) {
      selectedSegmentId.value = firstTrace.segmentId;
    }
  },
  { immediate: true },
);

function selectSegment(segmentId: string) {
  selectedSegmentId.value = segmentId;
  const traceIdx = doc.value.traceSteps.findIndex((t) => t.segmentId === segmentId);
  if (traceIdx >= 0) {
    activeTraceIndex.value = traceIdx;
  }
}

function handleExternalSelect(segmentId: string) {
  stopPlayback();
  selectSegment(segmentId);
}

function goTrace(idx: number) {
  const list = doc.value.traceSteps;
  if (list.length === 0) return;
  const clamped = Math.max(0, Math.min(idx, list.length - 1));
  activeTraceIndex.value = clamped;
  const step = list[clamped];
  if (step) {
    selectSegment(step.segmentId);
  }
}

function togglePlayback() {
  if (playing.value) {
    stopPlayback();
    return;
  }
  if (activeTraceIndex.value >= doc.value.traceSteps.length - 1) {
    goTrace(0);
  }
  playing.value = true;
  timer = setInterval(() => {
    if (activeTraceIndex.value >= doc.value.traceSteps.length - 1) {
      stopPlayback();
      return;
    }
    goTrace(activeTraceIndex.value + 1);
  }, 1600);
}

function resetTrace() {
  stopPlayback();
  goTrace(0);
}

function segmentBarClasses(seg: PdfPhysicalSegment, selected: boolean): string {
  if (selected) {
    return "bg-[#0066cc] text-white font-semibold ring-1 ring-inset ring-[#004c99]/35 dark:bg-[#0071e3] dark:text-white dark:ring-white/25";
  }
  if (seg.revision === 2) {
    if (seg.kind === "xref" || seg.kind === "trailer" || seg.kind === "eof") {
      return "bg-[#0066cc]/[0.18] text-[#004494] ring-1 ring-inset ring-[#0066cc]/40 hover:bg-[#0066cc]/[0.25] dark:bg-[#0a84ff]/[0.28] dark:text-[#a6d1ff] dark:ring-[#64b0ff]/45 dark:hover:bg-[#0a84ff]/[0.36]";
    }
    return "bg-[#0066cc]/[0.10] text-[#0055b3] ring-1 ring-inset ring-[#0066cc]/25 hover:bg-[#0066cc]/[0.16] dark:bg-[#0a84ff]/[0.16] dark:text-[#7ab8ff] dark:ring-[#409cff]/35 dark:hover:bg-[#0a84ff]/[0.24]";
  }
  if (seg.kind === "xref" || seg.kind === "trailer" || seg.kind === "eof") {
    return "bg-[#2c2c2e] text-[#f5f5f7] ring-1 ring-inset ring-black/15 hover:bg-[#1d1d1f] dark:bg-[#48484d] dark:text-white dark:ring-white/[0.18] dark:hover:bg-[#56565c]";
  }
  if (seg.kind === "stream-object") {
    return "bg-[#e5e5ea] text-[#1d1d1f] ring-1 ring-inset ring-black/[0.08] hover:bg-[#dadce2] dark:bg-[#323236] dark:text-[#f5f5f7] dark:ring-white/[0.11] dark:hover:bg-[#3d3d42]";
  }
  return "bg-white text-[#1d1d1f] ring-1 ring-inset ring-black/[0.07] hover:bg-[#eaeaef] dark:bg-[#262629] dark:text-[#ebebf0] dark:ring-white/[0.08] dark:hover:bg-[#323236]";
}
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col gap-3">
    <!-- 顶部合并卡：模式控制 + 倒序演练 + 物理字节切片分布 -->
    <section
      class="shrink-0 space-y-2 rounded-lg border border-foreground/[0.08] bg-card px-4 py-2.5"
      aria-label="结构演练控制与 PDF 物理字节切片分布"
    >
      <div class="flex flex-wrap items-center justify-between gap-2.5">
        <div class="flex flex-wrap items-center gap-2.5">
          <div
            class="inline-flex items-center rounded-full bg-muted p-0.5"
            role="group"
            aria-label="选择 PDF 物理结构模式"
          >
            <button
              type="button"
              class="rounded-full px-3 py-1 text-[12px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
              :class="
                mode === 'single'
                  ? 'bg-card font-semibold text-foreground ring-1 ring-foreground/[0.06]'
                  : 'text-muted-foreground hover:text-foreground'
              "
              :aria-pressed="mode === 'single'"
              @click="mode = 'single'"
            >
              标准单版本 PDF
            </button>
            <button
              type="button"
              class="inline-flex items-center gap-1 rounded-full px-3 py-1 text-[12px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
              :class="
                mode === 'incremental'
                  ? 'bg-card font-semibold text-foreground ring-1 ring-foreground/[0.06]'
                  : 'text-muted-foreground hover:text-foreground'
              "
              :aria-pressed="mode === 'incremental'"
              @click="mode = 'incremental'"
            >
              <GitBranch class="size-3.5" aria-hidden="true" />
              含签章增量修订（Rev 1 → Rev 2）
            </button>
          </div>
          <span class="text-[12px] tabular-nums text-muted-foreground">
            文件总长 {{ doc.totalBytes.toLocaleString() }} B
          </span>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <div
            class="flex flex-wrap items-center gap-1"
            role="group"
            aria-label="解析器倒序寻址演练"
          >
            <span class="mr-0.5 text-[12px] text-muted-foreground">读取顺序</span>
            <Button
              type="button"
              size="icon"
              variant="outline"
              class="size-7"
              aria-label="重置倒序寻址到第一步"
              title="重置"
              @click="resetTrace"
            >
              <RotateCcw class="size-3.5" />
            </Button>
            <Button
              type="button"
              size="icon"
              variant="outline"
              class="size-7"
              :disabled="activeTraceIndex <= 0"
              aria-label="上一步"
              title="上一步"
              @click="goTrace(activeTraceIndex - 1)"
            >
              <ChevronLeft class="size-3.5" />
            </Button>
            <Button
              type="button"
              size="xs"
              :variant="playing ? 'secondary' : 'default'"
              @click="togglePlayback"
            >
              <Pause v-if="playing" class="size-3" />
              <Play v-else class="size-3" />
              {{ playing ? "暂停" : "自动演练" }}
            </Button>
            <Button
              type="button"
              size="icon"
              variant="outline"
              class="size-7"
              :disabled="activeTraceIndex >= doc.traceSteps.length - 1"
              aria-label="下一步"
              title="下一步"
              @click="goTrace(activeTraceIndex + 1)"
            >
              <ChevronRight class="size-3.5" />
            </Button>
            <span class="ml-1 text-[12px] font-semibold tabular-nums text-foreground">
              {{ activeTraceIndex + 1 }} / {{ doc.traceSteps.length }}
            </span>
          </div>

          <div class="hidden shrink-0 items-center gap-1 sm:flex">
            <button
              v-for="(step, idx) in doc.traceSteps"
              :key="step.id"
              type="button"
              class="size-2 rounded-full transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
              :class="
                idx === activeTraceIndex ? 'bg-primary' : 'bg-foreground/20 hover:bg-foreground/40'
              "
              :aria-label="step.title"
              :aria-current="idx === activeTraceIndex ? 'step' : undefined"
              @click="
                stopPlayback();
                goTrace(idx);
              "
            />
          </div>
        </div>
      </div>

      <div
        v-if="activeTrace"
        aria-live="polite"
        class="flex flex-wrap items-baseline gap-x-2 gap-y-0.5 border-t border-foreground/[0.06] pt-2 text-[12px]"
      >
        <span class="shrink-0 font-semibold text-primary">{{ activeTrace.title }}</span>
        <span class="text-apple-ink-80">{{ activeTrace.description }}</span>
      </div>

      <div class="space-y-1.5 border-t border-foreground/[0.06] pt-2">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <span class="font-display text-[13px] font-semibold tracking-[-0.015em] text-foreground">
            物理字节布局（Header → Body 对象 → xref → trailer → startxref → %%EOF）
          </span>
          <div class="flex flex-wrap items-center gap-3 text-[11px] text-muted-foreground">
            <span class="inline-flex items-center gap-1.5">
              <span
                class="size-2.5 rounded-full bg-white ring-1 ring-inset ring-black/20 dark:bg-[#323236] dark:ring-white/25"
                aria-hidden="true"
              />
              Rev 1 对象
            </span>
            <span class="inline-flex items-center gap-1.5">
              <span
                class="size-2.5 rounded-full bg-[#2c2c2e] dark:bg-[#56565c] dark:ring-1 dark:ring-inset dark:ring-white/25"
                aria-hidden="true"
              />
              索引尾 (xref / EOF)
            </span>
            <span v-if="mode === 'incremental'" class="inline-flex items-center gap-1.5">
              <span
                class="size-2.5 rounded-full bg-[#0066cc]/20 ring-1 ring-inset ring-[#0066cc]/45 dark:bg-[#0a84ff]/30 dark:ring-[#64b0ff]/60"
                aria-hidden="true"
              />
              Rev 2 增量追加
            </span>
            <span
              class="inline-flex items-center gap-1.5 font-medium text-[#0066cc] dark:text-[#5eacff]"
            >
              <span
                class="size-2.5 rounded-full bg-[#0066cc] dark:bg-[#0071e3] dark:ring-1 dark:ring-inset dark:ring-white/25"
                aria-hidden="true"
              />
              当前聚焦
            </span>
          </div>
        </div>

        <div
          ref="barTrack"
          class="byte-layout-track flex min-h-10 w-full gap-1.5 overflow-x-auto scroll-px-6 rounded-md bg-[#f2f2f5] p-1 ring-1 ring-inset ring-black/[0.05] dark:bg-[#121214] dark:ring-white/[0.06]"
        >
          <button
            v-for="seg in doc.segments"
            :key="seg.id"
            :data-segment-id="seg.id"
            type="button"
            class="group relative flex min-w-max flex-col items-center justify-center rounded-[6px] px-2 py-1 text-center text-[11px] leading-tight transition-[background-color,color,transform] duration-150 active:scale-[0.98] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring motion-reduce:active:scale-100"
            :style="{ flexGrow: seg.byteLength, flexShrink: 0, flexBasis: 'auto' }"
            :class="segmentBarClasses(seg, selectedSegmentId === seg.id)"
            :title="`${seg.label} · Rev ${seg.revision} · 偏移 ${seg.byteOffset} B · 长度 ${seg.byteLength} B`"
            :aria-label="`${seg.label}，Rev ${seg.revision}，偏移 ${seg.byteOffset} 字节，长度 ${seg.byteLength} 字节`"
            :aria-pressed="selectedSegmentId === seg.id"
            @click="handleExternalSelect(seg.id)"
          >
            <span class="whitespace-nowrap font-semibold">{{ seg.shortLabel }}</span>
            <span
              class="mt-0.5 whitespace-nowrap text-[10px] tabular-nums"
              :class="selectedSegmentId === seg.id ? 'text-white/85' : 'opacity-75'"
            >
              {{ seg.byteLength }}B
            </span>
          </button>
        </div>
      </div>
    </section>

    <!-- 三栏主工作区：Monaco 物理源码 | 可拖拽 COS 拓扑 | 当前区块详单 -->
    <div
      class="grid min-h-0 flex-1 gap-3 lg:grid-cols-[minmax(320px,1.05fr)_minmax(340px,1.15fr)_minmax(240px,0.78fr)]"
    >
      <StructureSourceMonaco
        :doc="doc"
        :selected-segment-id="selectedSegmentId"
        @select-segment="handleExternalSelect"
      />

      <section
        class="flex min-h-0 flex-col rounded-lg border border-foreground/[0.08] bg-card p-3.5 max-lg:min-h-[360px]"
      >
        <CosTopologyGraph
          :doc="doc"
          :selected-segment-id="selectedSegmentId"
          @select-segment="handleExternalSelect"
        />
      </section>

      <!-- 右栏：当前选中区段详单 -->
      <aside
        class="flex min-h-0 flex-col gap-2.5 overflow-y-auto overscroll-contain rounded-lg border border-foreground/[0.08] bg-card p-3.5"
      >
        <template v-if="selectedSegment">
          <div class="space-y-1">
            <h3 class="font-display text-[15px] font-semibold tracking-[-0.015em] text-foreground">
              {{ selectedSegment.label }}
            </h3>
            <div class="text-[11px] tabular-nums text-muted-foreground">
              Rev {{ selectedSegment.revision }} · 偏移 {{ selectedSegment.byteOffset }} B · 长度
              {{ selectedSegment.byteLength }} B
            </div>
          </div>

          <p class="text-[13px] leading-[1.45] text-apple-ink-80">
            {{ selectedSegment.summary }}
          </p>

          <div
            v-if="selectedSegment.overriddenBy"
            class="flex flex-wrap items-center justify-between gap-2 rounded-md border border-amber-500/30 bg-amber-50/80 px-2.5 py-2 text-[12px] text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/10 dark:text-amber-200"
          >
            <span>该旧版本对象字节仍在原位，但已被 Rev 2 同号对象在 xref 中覆盖。</span>
            <Button
              type="button"
              size="xs"
              variant="outline"
              @click="handleExternalSelect(selectedSegment.overriddenBy!)"
            >
              查看新版对象
            </Button>
          </div>

          <div
            v-if="selectedSegment.dictKeys.length > 0"
            class="space-y-1.5 border-t border-foreground/[0.06] pt-2.5"
          >
            <div class="text-[12px] font-semibold text-foreground">关键字典键语义</div>
            <ul class="divide-y divide-foreground/[0.06]">
              <li
                v-for="key in selectedSegment.dictKeys"
                :key="key"
                class="flex items-baseline gap-2 py-1 text-[12px]"
              >
                <code class="w-20 shrink-0 font-mono text-[11px] font-semibold text-primary">
                  {{ key }}
                </code>
                <span class="text-muted-foreground">
                  {{ DICT_KEY_COMMENTS[key] ?? "PDF 结构字段" }}
                </span>
              </li>
            </ul>
          </div>
        </template>
      </aside>
    </div>
  </div>
</template>

<style>
@property --byte-fade-start {
  syntax: "<length>";
  inherits: false;
  initial-value: 0px;
}

@property --byte-fade-end {
  syntax: "<length>";
  inherits: false;
  initial-value: 0px;
}

@supports (animation-timeline: scroll()) {
  .byte-layout-track {
    --byte-fade-size: 1.5rem;
    mask:
      linear-gradient(black, black) no-clip subtract,
      linear-gradient(to right, black, transparent) 0 0 / var(--byte-fade-start) 100% no-repeat
        no-clip,
      linear-gradient(to right, transparent, black) 100% 0 / var(--byte-fade-end) 100% no-repeat
        no-clip;
    animation:
      byte-fade-reveal-start linear both,
      byte-fade-hide-end linear both;
    animation-timeline: scroll(self inline);
    animation-range:
      0 var(--byte-fade-size),
      calc(100% - var(--byte-fade-size)) 100%;
  }
}

@keyframes byte-fade-reveal-start {
  to {
    --byte-fade-start: var(--byte-fade-size);
  }
}

@keyframes byte-fade-hide-end {
  from {
    --byte-fade-end: var(--byte-fade-size);
  }
}

@media (forced-colors: active) {
  .byte-layout-track button[aria-pressed="true"] {
    outline: 2px solid Highlight;
    outline-offset: 1px;
  }
}
</style>
