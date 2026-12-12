<script setup lang="ts">
import { ChevronLeft, ChevronRight, GitBranch, Pause, Play, RotateCcw } from "@lucide/vue";
import { computed, nextTick, onBeforeUnmount, ref, useTemplateRef, watch } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { DICT_KEY_COMMENTS } from "@/features/workbench/pdfStreamSyntax";
import {
  buildPdfStructureDocument,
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

function segmentBarColor(seg: PdfPhysicalSegment): string {
  if (seg.kind === "header") return "bg-slate-500/75 text-white";
  if (seg.kind === "xref") return "bg-amber-500/80 text-white";
  if (seg.kind === "trailer" || seg.kind === "eof") return "bg-emerald-600/80 text-white";
  if (seg.kind === "stream-object") return "bg-sky-600/80 text-white";
  return seg.revision === 2
    ? "bg-primary text-primary-foreground"
    : "bg-foreground/75 text-background";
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

function nodeBoxClasses(role: string, selected: boolean): string {
  if (selected) {
    return "fill-primary/14 stroke-primary stroke-[2]";
  }
  if (role === "superseded") {
    return "fill-muted/70 stroke-muted-foreground/40 stroke-1";
  }
  if (role === "sig" || role === "annot") {
    return "fill-amber-500/10 stroke-amber-600/50 stroke-[1.25]";
  }
  if (role === "entry") {
    return "fill-emerald-500/10 stroke-emerald-600/50 stroke-[1.25]";
  }
  return "fill-card stroke-foreground/25 stroke-[1.25]";
}

function findNode(id: string) {
  return doc.value.nodes.find((n) => n.id === id);
}
</script>

<template>
  <div class="flex flex-col gap-4">
    <!-- 控制栏与模式切换 -->
    <section
      class="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-foreground/[0.08] bg-card px-4 py-3"
    >
      <div class="flex flex-wrap items-center gap-2">
        <span class="text-[12px] font-semibold text-foreground">文件形态</span>
        <div class="inline-flex items-center gap-1" role="group" aria-label="选择 PDF 物理结构模式">
          <Button
            type="button"
            size="sm"
            :variant="mode === 'single' ? 'default' : 'outline'"
            :aria-pressed="mode === 'single'"
            @click="mode = 'single'"
          >
            标准单版本 PDF
          </Button>
          <Button
            type="button"
            size="sm"
            :variant="mode === 'incremental' ? 'default' : 'outline'"
            :aria-pressed="mode === 'incremental'"
            @click="mode = 'incremental'"
          >
            <GitBranch class="size-3.5" />
            含签章增量修订（Rev 1 → Rev 2）
          </Button>
        </div>
        <StatusBadge class="tabular-nums">总计 {{ doc.totalBytes }} 字节</StatusBadge>
      </div>

      <div class="flex flex-wrap items-center gap-1.5" role="group" aria-label="解析器倒序寻址演练">
        <span class="mr-1 text-[12px] text-muted-foreground">解析器读取顺序</span>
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
        <span class="ml-1 text-[12px] font-medium tabular-nums text-foreground">
          {{ activeTraceIndex + 1 }} / {{ doc.traceSteps.length }}
        </span>
      </div>
    </section>

    <!-- 解析步骤说明条 -->
    <div
      v-if="activeTrace"
      aria-live="polite"
      class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-primary/20 bg-primary/[0.06] px-4 py-2.5 text-[13px]"
    >
      <div class="flex min-w-0 flex-col gap-0.5 sm:flex-row sm:items-center sm:gap-2">
        <span class="shrink-0 font-semibold text-primary">{{ activeTrace.title }}</span>
        <span class="text-foreground/90">{{ activeTrace.description }}</span>
      </div>
      <div class="flex shrink-0 items-center gap-1">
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

    <!-- 物理字节切片比例条 -->
    <section
      class="space-y-2 rounded-lg border border-foreground/[0.08] bg-card p-4"
      aria-label="PDF 物理字节切片分布"
    >
      <div class="flex flex-wrap items-center justify-between gap-2 text-[12px]">
        <span class="font-semibold text-foreground">
          物理字节布局（Header → Body 对象 → xref → trailer → startxref → %%EOF）
        </span>
        <span class="text-muted-foreground">
          点击任意字节切片，联动定位左侧真实偏移源码与右侧 COS 对象拓扑
        </span>
      </div>
      <div
        class="flex min-h-10 w-full overflow-x-auto rounded-md border border-foreground/[0.08] p-1"
      >
        <button
          v-for="seg in doc.segments"
          :key="seg.id"
          type="button"
          class="group relative flex min-w-[44px] flex-col items-center justify-center rounded-[5px] px-1.5 py-1 text-center text-[11px] leading-tight transition-opacity focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring"
          :style="{ flexGrow: Math.max(seg.byteLength, 32), flexBasis: '0px' }"
          :class="[
            segmentBarColor(seg),
            selectedSegmentId === seg.id
              ? 'ring-2 ring-primary ring-offset-1 ring-offset-card opacity-100'
              : 'opacity-80 hover:opacity-100',
          ]"
          :aria-pressed="selectedSegmentId === seg.id"
          @click="
            stopPlayback();
            void selectSegment(seg.id);
          "
        >
          <span class="w-full truncate font-medium">{{ seg.shortLabel }}</span>
          <span class="tabular-nums opacity-85">{{ seg.byteLength }}B</span>
        </button>
      </div>
    </section>

    <!-- 左右主工作区：真实偏移源码 vs COS 引用拓扑与字典剖析 -->
    <div class="grid gap-4 lg:grid-cols-[minmax(360px,1.15fr)_minmax(320px,1fr)]">
      <!-- 左侧源码区 -->
      <section
        class="flex min-h-[420px] flex-col overflow-hidden rounded-lg border border-foreground/[0.08] bg-card"
      >
        <div
          class="flex items-center justify-between gap-2 border-b border-foreground/[0.08] px-4 py-2.5"
        >
          <h2 class="text-[14px] font-semibold text-foreground">
            最小合法 PDF 物理源码（含精确字节偏移）
          </h2>
          <span class="text-[11px] text-muted-foreground">
            点击蓝色间接引用（如 <code class="font-mono">3 0 R</code>）直接跳转
          </span>
        </div>

        <div
          ref="sourceContainer"
          class="max-h-[540px] flex-1 overflow-auto bg-secondary/40 p-2 font-mono text-[12px] leading-[1.6]"
        >
          <div
            v-for="line in doc.lines"
            :key="`${doc.mode}-${line.lineNumber}`"
            :data-line-number="line.lineNumber"
            role="button"
            tabindex="0"
            class="flex items-baseline gap-2.5 rounded-xs px-2 py-0.5 transition-colors focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              line.segmentId === selectedSegmentId
                ? 'bg-primary/12 text-foreground'
                : 'text-foreground/85 hover:bg-muted/70'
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
              class="w-16 shrink-0 select-none text-right text-[11px] tabular-nums text-muted-foreground"
              title="十进制文件字节偏移"
            >
              +{{ String(line.byteOffset).padStart(4, "0") }}
            </span>
            <span class="min-w-0 flex-1 whitespace-pre-wrap break-all">
              <template v-for="(part, idx) in splitLineTokens(line)" :key="idx">
                <button
                  v-if="part.targetSegmentId"
                  type="button"
                  class="mx-0.5 inline-flex items-center rounded-xs bg-primary/15 px-1 font-semibold text-primary underline decoration-primary/40 underline-offset-2 hover:bg-primary/25 focus-visible:outline-2 focus-visible:outline-ring"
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

      <!-- 右侧：COS 对象引用拓扑 + 当前选中段剖析 -->
      <div class="flex flex-col gap-4">
        <section class="rounded-lg border border-foreground/[0.08] bg-card p-4">
          <div class="mb-2 flex items-center justify-between gap-2">
            <h2 class="text-[14px] font-semibold text-foreground">COS 对象引用拓扑图</h2>
            <span class="text-[11px] text-muted-foreground">
              {{ mode === "incremental" ? "展示 Rev 2 增量覆盖 3 0 obj" : "标准间接引用树" }}
            </span>
          </div>

          <div
            class="overflow-x-auto rounded-md border border-foreground/[0.06] bg-background/60 p-2"
          >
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
                  <path d="M 0 1.5 L 9 5 L 0 8.5 z" class="fill-muted-foreground/70" />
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
                    class="stroke-muted-foreground/55"
                    stroke-width="1.4"
                    :stroke-dasharray="edge.dashed ? '4 3' : undefined"
                    marker-end="url(#cos-arrow)"
                  />
                  <text
                    :x="(findNode(edge.from)!.x + findNode(edge.to)!.x) / 2 + 62"
                    :y="(findNode(edge.from)!.y + findNode(edge.to)!.y) / 2 + 17"
                    text-anchor="middle"
                    class="fill-muted-foreground text-[10px] font-medium"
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
                  :class="nodeBoxClasses(node.role, node.segmentId === selectedSegmentId)"
                />
                <text
                  :x="node.x + 62"
                  :y="node.y + 18"
                  text-anchor="middle"
                  class="fill-foreground text-[11px] font-semibold"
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
        </section>

        <!-- 当前选中区段详单 -->
        <section
          v-if="selectedSegment"
          class="space-y-3 rounded-lg border border-foreground/[0.08] bg-card p-4"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <h3 class="text-[15px] font-semibold text-foreground">{{ selectedSegment.label }}</h3>
            <div class="flex items-center gap-1.5">
              <StatusBadge :tone="selectedSegment.revision === 2 ? 'ok' : 'neutral'">
                Rev {{ selectedSegment.revision }}
              </StatusBadge>
              <StatusBadge class="tabular-nums">
                偏移 {{ selectedSegment.byteOffset }} B · 长度 {{ selectedSegment.byteLength }} B
              </StatusBadge>
            </div>
          </div>

          <p class="text-[13px] leading-relaxed text-muted-foreground">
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

          <div v-if="selectedSegment.dictKeys.length > 0" class="space-y-1.5">
            <div class="text-[12px] font-semibold text-foreground">关键字典键语义</div>
            <ul class="space-y-1">
              <li
                v-for="key in selectedSegment.dictKeys"
                :key="key"
                class="flex items-baseline gap-2 text-[12px]"
              >
                <code
                  class="shrink-0 rounded-xs bg-muted px-1.5 py-0.5 font-mono text-[11px] font-semibold text-primary"
                >
                  {{ key }}
                </code>
                <span class="text-muted-foreground">
                  {{ DICT_KEY_COMMENTS[key] ?? "PDF 结构字段" }}
                </span>
              </li>
            </ul>
          </div>
        </section>
      </div>
    </div>
  </div>
</template>
