<script setup lang="ts">
import { ChevronLeft, ChevronRight, GitBranch, Pause, Play, RotateCcw } from "@lucide/vue";
import { computed, nextTick, onBeforeUnmount, ref, useTemplateRef, watch } from "vue";
import { Button } from "@/components/ui/button";
import { DICT_KEY_COMMENTS } from "@/features/workbench/pdfStreamSyntax";
import {
  buildPdfStructureDocument,
  type CosGraphNode,
  type PdfPhysicalSegment,
  type PdfSourceLine,
  type StructureMode,
} from "../engine/pdfStructureModel";

const mode = ref<StructureMode>("incremental");
const doc = computed(() => buildPdfStructureDocument(mode.value));

const selectedSegmentId = ref<string>("eof-2");
const activeTraceIndex = ref<number>(0);
const playing = ref(false);
const sourceContainer = useTemplateRef<HTMLDivElement>("sourceContainer");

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

async function selectSegment(segmentId: string) {
  selectedSegmentId.value = segmentId;
  const traceIdx = doc.value.traceSteps.findIndex((t) => t.segmentId === segmentId);
  if (traceIdx >= 0) {
    activeTraceIndex.value = traceIdx;
  }
  await nextTick();
  const seg = doc.value.segments.find((s) => s.id === segmentId);
  if (!seg || !sourceContainer.value) return;
  const targetLine = sourceContainer.value.querySelector<HTMLElement>(
    `[data-line-number="${seg.lineStart}"]`,
  );
  targetLine?.scrollIntoView({ block: "nearest", inline: "nearest" });
}

function goTrace(idx: number) {
  const list = doc.value.traceSteps;
  if (list.length === 0) return;
  const clamped = Math.max(0, Math.min(idx, list.length - 1));
  activeTraceIndex.value = clamped;
  const step = list[clamped];
  if (step) {
    void selectSegment(step.segmentId);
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

function splitLineTokens(line: PdfSourceLine): Array<{ text: string; targetSegmentId?: string }> {
  if (line.refs.length === 0) {
    return [{ text: line.text }];
  }
  const tokens: Array<{ text: string; targetSegmentId?: string }> = [];
  const regex = /\b(\d+\s+0\s+R)\b/g;
  let lastIndex = 0;
  let match: RegExpExecArray | null = regex.exec(line.text);
  while (match) {
    if (match.index > lastIndex) {
      tokens.push({ text: line.text.slice(lastIndex, match.index) });
    }
    const foundRef = line.refs.find((r) => r.token === match![0]);
    tokens.push({
      text: match[0],
      targetSegmentId: foundRef?.targetSegmentId,
    });
    lastIndex = match.index + match[0].length;
    match = regex.exec(line.text);
  }
  if (lastIndex < line.text.length) {
    tokens.push({ text: line.text.slice(lastIndex) });
  }
  return tokens;
}

function nodeBoxClasses(node: CosGraphNode, selected: boolean): string {
  if (selected) {
    return "fill-primary/10 stroke-primary stroke-[2]";
  }
  if (node.role === "superseded") {
    return "fill-muted/70 stroke-muted-foreground/35 stroke-1";
  }
  if (node.revision === 2) {
    return "fill-card stroke-foreground/45 stroke-[1.5]";
  }
  return "fill-card stroke-foreground/25 stroke-[1.25]";
}

function findNode(id: string) {
  return doc.value.nodes.find((n) => n.id === id);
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
          @click="
            stopPlayback();
            void selectSegment(seg.id);
          "
        >
          <span class="w-full truncate font-semibold">{{ seg.shortLabel }}</span>
          <span class="mt-0.5 tabular-nums opacity-80">{{ seg.byteLength }}B</span>
        </button>
      </div>
    </section>

    <!-- 左右主工作区：Near-Black PDF 源码 vs COS 拓扑与结构剖析 -->
    <div class="grid gap-5 lg:grid-cols-[minmax(360px,1.15fr)_minmax(340px,1fr)]">
      <!-- 左侧源码区（Apple Near-Black Tile） -->
      <section
        class="flex min-h-[460px] flex-col overflow-hidden rounded-lg bg-[#1d1d1f] text-[#f5f5f7] dark:bg-[#141416] dark:ring-1 dark:ring-white/[0.08]"
      >
        <div
          class="flex flex-wrap items-center justify-between gap-2 border-b border-white/[0.08] px-5 py-3.5"
        >
          <h2 class="font-display text-[15px] font-semibold tracking-[-0.015em] text-white">
            最小合法 PDF 物理源码（真实字节偏移）
          </h2>
          <span class="text-[12px] text-[#cccccc]">
            点击 <code class="font-mono text-[#2997ff]">3 0 R</code> 跳转目标对象
          </span>
        </div>

        <div
          ref="sourceContainer"
          class="max-h-[580px] flex-1 overflow-auto p-3 font-mono text-[12px] leading-[1.65]"
        >
          <div
            v-for="line in doc.lines"
            :key="`${doc.mode}-${line.lineNumber}`"
            :data-line-number="line.lineNumber"
            role="button"
            tabindex="0"
            class="flex items-baseline gap-3 rounded-xs border-l-2 px-2.5 py-0.5 transition-colors focus-visible:outline-2 focus-visible:outline-[#2997ff]"
            :class="
              line.segmentId === selectedSegmentId
                ? 'border-l-[#2997ff] bg-[#2997ff]/16 text-white'
                : 'border-l-transparent text-[#d2d2d7] hover:bg-white/[0.05]'
            "
            @click="
              stopPlayback();
              void selectSegment(line.segmentId);
            "
            @keydown.enter.prevent="
              stopPlayback();
              void selectSegment(line.segmentId);
            "
          >
            <span
              class="w-16 shrink-0 select-none text-right text-[11px] tabular-nums text-white/40"
              title="十进制文件字节偏移"
            >
              +{{ String(line.byteOffset).padStart(4, "0") }}
            </span>
            <span class="min-w-0 flex-1 whitespace-pre-wrap break-all">
              <template v-for="(part, idx) in splitLineTokens(line)" :key="idx">
                <button
                  v-if="part.targetSegmentId"
                  type="button"
                  class="mx-0.5 inline-flex items-center rounded-xs bg-[#2997ff]/15 px-1.5 font-semibold text-[#2997ff] underline decoration-[#2997ff]/40 underline-offset-2 hover:bg-[#2997ff]/25 focus-visible:outline-2 focus-visible:outline-[#2997ff]"
                  @click.stop="
                    stopPlayback();
                    void selectSegment(part.targetSegmentId);
                  "
                >
                  {{ part.text }}
                </button>
                <span v-else>{{ part.text }}</span>
              </template>
            </span>
          </div>
        </div>
      </section>

      <!-- 右侧合并卡片：COS 引用拓扑 + 当前区块详单 -->
      <section
        class="flex flex-col divide-y divide-foreground/[0.06] rounded-lg border border-foreground/[0.08] bg-card p-5 sm:p-6"
      >
        <div class="space-y-3 pb-5">
          <div class="flex items-center justify-between gap-2">
            <h2 class="font-display text-[15px] font-semibold tracking-[-0.015em] text-foreground">
              COS 对象引用拓扑图
            </h2>
            <span class="text-[12px] text-muted-foreground">
              {{ mode === "incremental" ? "展示 Rev 2 增量覆盖 3 0 obj" : "标准间接引用树" }}
            </span>
          </div>

          <div class="overflow-x-auto rounded-md bg-background/70 p-2.5 dark:bg-[#141416]">
            <svg
              role="img"
              :aria-label="
                mode === 'incremental'
                  ? 'PDF 增量更新 COS 对象拓扑图'
                  : 'PDF 标准结构 COS 对象拓扑图'
              "
              viewBox="0 0 545 340"
              class="h-auto w-full min-w-[420px]"
            >
              <defs>
                <marker
                  id="cos-arrow"
                  viewBox="0 0 10 10"
                  refX="8"
                  refY="5"
                  markerWidth="6"
                  markerHeight="6"
                  orient="auto-start-reverse"
                >
                  <path d="M 0 1.5 L 9 5 L 0 8.5 z" class="fill-muted-foreground/65" />
                </marker>
              </defs>

              <!-- 有向连线 -->
              <g v-for="(edge, idx) in doc.edges" :key="idx">
                <template v-if="findNode(edge.from) && findNode(edge.to)">
                  <line
                    :x1="findNode(edge.from)!.x + 62"
                    :y1="findNode(edge.from)!.y + 22"
                    :x2="findNode(edge.to)!.x + 62"
                    :y2="findNode(edge.to)!.y + 22"
                    class="stroke-muted-foreground/45"
                    stroke-width="1.35"
                    :stroke-dasharray="edge.dashed ? '4 3' : undefined"
                    marker-end="url(#cos-arrow)"
                  />
                  <text
                    :x="(findNode(edge.from)!.x + findNode(edge.to)!.x) / 2 + 62"
                    :y="(findNode(edge.from)!.y + findNode(edge.to)!.y) / 2 + 17"
                    text-anchor="middle"
                    class="fill-muted-foreground text-[10px] font-normal"
                  >
                    {{ edge.label }}
                  </text>
                </template>
              </g>

              <!-- 节点卡片 -->
              <g
                v-for="node in doc.nodes"
                :key="node.id"
                class="cursor-pointer"
                tabindex="0"
                role="button"
                :aria-label="`定位对象 ${node.label} ${node.sublabel}`"
                @click="
                  stopPlayback();
                  void selectSegment(node.segmentId);
                "
                @keydown.enter.prevent="
                  stopPlayback();
                  void selectSegment(node.segmentId);
                "
              >
                <rect
                  :x="node.x"
                  :y="node.y"
                  width="124"
                  height="44"
                  rx="8"
                  :stroke-dasharray="node.role === 'superseded' ? '4 3' : undefined"
                  :class="nodeBoxClasses(node, node.segmentId === selectedSegmentId)"
                />
                <text
                  :x="node.x + 62"
                  :y="node.y + 18"
                  text-anchor="middle"
                  class="text-[11px] font-semibold"
                  :class="node.segmentId === selectedSegmentId ? 'fill-primary' : 'fill-foreground'"
                >
                  {{ node.label }}
                </text>
                <text
                  :x="node.x + 62"
                  :y="node.y + 33"
                  text-anchor="middle"
                  class="fill-muted-foreground text-[10px]"
                >
                  {{ node.sublabel }}
                </text>
              </g>
            </svg>
          </div>
        </div>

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
              @click="
                stopPlayback();
                void selectSegment(selectedSegment.overriddenBy!);
              "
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
