<script setup lang="ts">
import { ChevronLeft, ChevronRight, GitBranch, Pause, Play, RotateCcw } from "@lucide/vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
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
    return "bg-primary text-primary-foreground font-semibold opacity-100";
  }
  if (seg.revision === 2) {
    return "border-t-2 border-t-primary bg-primary/[0.12] text-primary hover:bg-primary/[0.18] dark:bg-primary/[0.2] dark:text-[#409cff]";
  }
  if (seg.kind === "xref" || seg.kind === "trailer" || seg.kind === "eof") {
    return "bg-[#1d1d1f]/85 text-white hover:bg-[#1d1d1f] dark:bg-[#e5e5ea]/85 dark:text-[#1d1d1f]";
  }
  if (seg.kind === "stream-object") {
    return "bg-[#dcdce3] text-[#1d1d1f] hover:bg-[#d2d2db] dark:bg-[#3a3a3e] dark:text-[#f5f5f7]";
  }
  return "bg-[#ececf0] text-[#1d1d1f] hover:bg-[#e2e2e8] dark:bg-[#2c2c2e] dark:text-[#f5f5f7]";
}
</script>

<template>
  <div class="flex flex-col gap-5 sm:gap-6">
    <!-- 控制与倒序演练卡片 -->
    <section
      class="flex flex-col gap-4 rounded-lg border border-foreground/[0.08] bg-card p-5 sm:p-6"
    >
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="flex flex-wrap items-center gap-3">
          <div
            class="inline-flex items-center rounded-full bg-muted p-1"
            role="group"
            aria-label="选择 PDF 物理结构模式"
          >
            <button
              type="button"
              class="rounded-full px-3.5 py-1.5 text-[13px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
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
              class="inline-flex items-center gap-1.5 rounded-full px-3.5 py-1.5 text-[13px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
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
            文件总长 {{ doc.totalBytes.toLocaleString() }} 字节
          </span>
        </div>

        <div
          class="flex flex-wrap items-center gap-1.5"
          role="group"
          aria-label="解析器倒序寻址演练"
        >
          <span class="mr-1 text-[12px] text-muted-foreground">读取顺序</span>
          <Button
            type="button"
            size="icon"
            variant="outline"
            aria-label="重置倒序寻址到第一步"
            title="重置"
            @click="resetTrace"
          >
            <RotateCcw />
          </Button>
          <Button
            type="button"
            size="icon"
            variant="outline"
            :disabled="activeTraceIndex <= 0"
            aria-label="上一步"
            title="上一步"
            @click="goTrace(activeTraceIndex - 1)"
          >
            <ChevronLeft />
          </Button>
          <Button
            type="button"
            size="sm"
            :variant="playing ? 'secondary' : 'default'"
            @click="togglePlayback"
          >
            <Pause v-if="playing" class="size-3.5" />
            <Play v-else class="size-3.5" />
            {{ playing ? "暂停" : "自动演练" }}
          </Button>
          <Button
            type="button"
            size="icon"
            variant="outline"
            :disabled="activeTraceIndex >= doc.traceSteps.length - 1"
            aria-label="下一步"
            title="下一步"
            @click="goTrace(activeTraceIndex + 1)"
          >
            <ChevronRight />
          </Button>
          <span class="ml-1.5 text-[12px] font-semibold tabular-nums text-foreground">
            {{ activeTraceIndex + 1 }} / {{ doc.traceSteps.length }}
          </span>
        </div>
      </div>

      <!-- 合并在控制卡内的发丝分隔解说条 -->
      <div
        v-if="activeTrace"
        aria-live="polite"
        class="flex flex-wrap items-center justify-between gap-3 border-t border-foreground/[0.06] pt-3.5 text-[13px]"
      >
        <div class="flex min-w-0 flex-col gap-0.5 sm:flex-row sm:items-baseline sm:gap-2.5">
          <span class="shrink-0 font-semibold text-primary">{{ activeTrace.title }}</span>
          <span class="text-apple-ink-80">{{ activeTrace.description }}</span>
        </div>
        <div class="flex shrink-0 items-center gap-1.5">
          <button
            v-for="(step, idx) in doc.traceSteps"
            :key="step.id"
            type="button"
            class="size-2.5 rounded-full transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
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
    </section>

    <!-- 物理字节切片比例条 -->
    <section
      class="space-y-3 rounded-lg border border-foreground/[0.08] bg-card p-5 sm:p-6"
      aria-label="PDF 物理字节切片分布"
    >
      <div class="flex flex-wrap items-center justify-between gap-2">
        <span class="font-display text-[15px] font-semibold tracking-[-0.015em] text-foreground">
          物理字节布局（Header → Body 对象 → xref → trailer → startxref → %%EOF）
        </span>
        <div class="flex flex-wrap items-center gap-3 text-[11px] text-muted-foreground">
          <span class="inline-flex items-center gap-1.5">
            <span class="size-2 rounded-full bg-[#dcdce3] dark:bg-[#3a3a3e]" aria-hidden="true" />
            Rev 1 对象
          </span>
          <span class="inline-flex items-center gap-1.5">
            <span
              class="size-2 rounded-full bg-[#1d1d1f]/85 dark:bg-[#e5e5ea]/85"
              aria-hidden="true"
            />
            索引尾 (xref / EOF)
          </span>
          <span v-if="mode === 'incremental'" class="inline-flex items-center gap-1.5">
            <span class="size-2 rounded-full bg-primary/35" aria-hidden="true" />
            Rev 2 增量追加
          </span>
          <span class="inline-flex items-center gap-1.5 text-primary">
            <span class="size-2 rounded-full bg-primary" aria-hidden="true" />
            当前聚焦
          </span>
        </div>
      </div>

      <div class="flex min-h-11 w-full gap-1 overflow-x-auto rounded-md bg-background/70 p-1.5">
        <button
          v-for="seg in doc.segments"
          :key="seg.id"
          type="button"
          class="group relative flex min-w-[48px] flex-col items-center justify-center rounded-[6px] px-2 py-1.5 text-center text-[11px] leading-tight transition-all duration-150 active:scale-[0.98] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring motion-reduce:active:scale-100"
          :style="{ flexGrow: Math.max(seg.byteLength, 32), flexBasis: '0px' }"
          :class="segmentBarClasses(seg, selectedSegmentId === seg.id)"
          :aria-pressed="selectedSegmentId === seg.id"
          @click="handleExternalSelect(seg.id)"
        >
          <span class="w-full truncate font-semibold">{{ seg.shortLabel }}</span>
          <span class="mt-0.5 tabular-nums opacity-80">{{ seg.byteLength }}B</span>
        </button>
      </div>
    </section>

    <!-- 左右主工作区：Monaco 物理源码 vs 可拖拽 COS 拓扑与结构剖析 -->
    <div class="grid gap-5 lg:grid-cols-[minmax(360px,1.15fr)_minmax(340px,1fr)]">
      <StructureSourceMonaco
        :doc="doc"
        :selected-segment-id="selectedSegmentId"
        @select-segment="handleExternalSelect"
      />

      <!-- 右侧合并卡片：可拖拽 COS 引用拓扑 + 当前区块详单 -->
      <section
        class="flex flex-col divide-y divide-foreground/[0.06] rounded-lg border border-foreground/[0.08] bg-card p-5 sm:p-6"
      >
        <CosTopologyGraph
          :doc="doc"
          :selected-segment-id="selectedSegmentId"
          @select-segment="handleExternalSelect"
        />

        <!-- 当前选中区段详单 -->
        <div v-if="selectedSegment" class="space-y-3 pt-5">
          <div class="flex flex-wrap items-baseline justify-between gap-2">
            <h3 class="font-display text-[17px] font-semibold tracking-[-0.015em] text-foreground">
              {{ selectedSegment.label }}
            </h3>
            <span class="text-[12px] tabular-nums text-muted-foreground">
              Rev {{ selectedSegment.revision }} · 偏移 {{ selectedSegment.byteOffset }} B · 长度
              {{ selectedSegment.byteLength }} B
            </span>
          </div>

          <p class="text-[14px] leading-[1.47] text-apple-ink-80">
            {{ selectedSegment.summary }}
          </p>

          <div
            v-if="selectedSegment.overriddenBy"
            class="flex flex-wrap items-center justify-between gap-2 rounded-md border border-amber-500/30 bg-amber-50/80 px-3 py-2 text-[12px] text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/10 dark:text-amber-200"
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

          <div v-if="selectedSegment.dictKeys.length > 0" class="space-y-2 pt-1">
            <div class="text-[12px] font-semibold text-foreground">关键字典键语义</div>
            <ul class="divide-y divide-foreground/[0.06]">
              <li
                v-for="key in selectedSegment.dictKeys"
                :key="key"
                class="flex items-baseline gap-2.5 py-1.5 text-[12px]"
              >
                <code class="w-24 shrink-0 font-mono text-[12px] font-semibold text-primary">
                  {{ key }}
                </code>
                <span class="text-muted-foreground">
                  {{ DICT_KEY_COMMENTS[key] ?? "PDF 结构字段" }}
                </span>
              </li>
            </ul>
          </div>
        </div>
      </section>
    </div>
  </div>
</template>
