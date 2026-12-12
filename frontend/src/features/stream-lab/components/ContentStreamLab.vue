<script setup lang="ts">
import {
  AlertTriangle,
  ChevronLeft,
  ChevronRight,
  Code2,
  ListOrdered,
  Pause,
  Play,
  RotateCcw,
  SkipForward,
} from "@lucide/vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { Button } from "@/components/ui/button";
import { Switch } from "@/components/ui/switch";
import { CONTENT_STREAM_PRESETS } from "../data/presets";
import {
  evaluateContentStream,
  fmtNum,
  LAB_PAGE_HEIGHT,
  LAB_PAGE_WIDTH,
} from "../engine/contentStreamInterpreter";
import LabPdfCanvasStage, {
  type CanvasAnchorPoint,
  type CanvasGuidePoint,
} from "./LabPdfCanvasStage.vue";

const props = defineProps<{
  incomingSnippet?: { title: string; code: string; token: number };
}>();

const selectedPresetId = ref(CONTENT_STREAM_PRESETS[0]!.id);
const codeText = ref(CONTENT_STREAM_PRESETS[0]!.code);
const customSnippetBanner = ref<string>("");
const leftMode = ref<"step" | "edit">("step");

const showGrid = ref(true);
const showAxes = ref(true);
const showPendingPath = ref(true);
const showCrosshair = ref(true);

const fullEvaluation = computed(() => evaluateContentStream(codeText.value));
const totalSteps = computed(() => fullEvaluation.value.instructions.length);
const stepCursor = ref(totalSteps.value);
const playing = ref(false);
const activeGuidePoint = ref<CanvasGuidePoint | null>(null);

let playTimer: ReturnType<typeof setInterval> | null = null;

function stopPlayback() {
  if (playTimer) {
    clearInterval(playTimer);
    playTimer = null;
  }
  playing.value = false;
}

onBeforeUnmount(() => {
  stopPlayback();
});

watch(totalSteps, (nextTotal) => {
  if (stepCursor.value > nextTotal) {
    stepCursor.value = nextTotal;
  }
});

watch(
  () => props.incomingSnippet?.token,
  () => {
    if (!props.incomingSnippet) return;
    stopPlayback();
    selectedPresetId.value = "";
    customSnippetBanner.value = `已载入速查示例：${props.incomingSnippet.title}`;
    codeText.value = props.incomingSnippet.code;
    stepCursor.value = evaluateContentStream(props.incomingSnippet.code).instructions.length;
    leftMode.value = "step";
  },
);

const currentEvaluation = computed(() => evaluateContentStream(codeText.value, stepCursor.value));

const activeInstruction = computed(() => {
  if (stepCursor.value <= 0) return null;
  return currentEvaluation.value.instructions[stepCursor.value - 1] ?? null;
});

function selectPreset(presetId: string) {
  const preset = CONTENT_STREAM_PRESETS.find((p) => p.id === presetId);
  if (!preset) return;
  stopPlayback();
  selectedPresetId.value = preset.id;
  customSnippetBanner.value = "";
  codeText.value = preset.code;
  stepCursor.value = evaluateContentStream(preset.code).instructions.length;
}

function resetCurrentPreset() {
  if (selectedPresetId.value) {
    selectPreset(selectedPresetId.value);
  } else {
    selectPreset(CONTENT_STREAM_PRESETS[0]!.id);
  }
}

function setStep(next: number) {
  stepCursor.value = Math.max(0, Math.min(next, totalSteps.value));
}

function togglePlayback() {
  if (playing.value) {
    stopPlayback();
    return;
  }
  if (stepCursor.value >= totalSteps.value) {
    stepCursor.value = 0;
  }
  playing.value = true;
  playTimer = setInterval(() => {
    if (stepCursor.value >= totalSteps.value) {
      stopPlayback();
      return;
    }
    stepCursor.value += 1;
  }, 550);
}

const activeAnchorPoint = computed<CanvasAnchorPoint | null>(() => {
  const pending = currentEvaluation.value.pendingPoints;
  if (pending.length > 0) {
    const pt = pending[pending.length - 1]!;
    return {
      x: pt.x,
      y: LAB_PAGE_HEIGHT - pt.y,
      label: "当前画笔",
    };
  }
  const primitives = currentEvaluation.value.primitives;
  const last = primitives[primitives.length - 1];
  if (last?.kind === "text") {
    return {
      x: last.svgX,
      y: LAB_PAGE_HEIGHT - last.svgY,
      label: "当前文本",
    };
  }
  return null;
});

function buildClipWrapperProps(clipIds: string[]) {
  if (clipIds.length === 0) return undefined;
  return `url(#${clipIds[clipIds.length - 1]})`;
}

function categoryBadgeText(cat: string): string {
  switch (cat) {
    case "graphics-state":
      return "状态栈 / 矩阵";
    case "color":
      return "色彩";
    case "path-build":
      return "路径构建";
    case "path-paint":
      return "落墨绘制";
    case "clip":
      return "裁剪";
    case "text":
      return "文本";
    default:
      return "其他";
  }
}

const activePreset = computed(() =>
  CONTENT_STREAM_PRESETS.find((p) => p.id === selectedPresetId.value),
);

const xGridLines = [60, 120, 180, 240, 300];
const yGridLines = [60, 120, 180, 240];
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col gap-3">
    <!-- 顶部预设切换 + 步进播放器 -->
    <section
      class="flex shrink-0 flex-col gap-2 rounded-lg border border-foreground/[0.08] bg-card px-4 py-2.5"
    >
      <div class="flex flex-wrap items-center justify-between gap-2.5">
        <!-- Apple configurator-option-chip 胶囊 -->
        <div class="flex flex-wrap items-center gap-1.5" role="group" aria-label="内置内容流案例">
          <button
            v-for="preset in CONTENT_STREAM_PRESETS"
            :key="preset.id"
            type="button"
            class="rounded-full border px-2.5 py-1 text-[12px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
            :class="
              selectedPresetId === preset.id
                ? 'border-primary bg-primary/[0.06] font-semibold text-primary ring-1 ring-primary'
                : 'border-foreground/[0.12] bg-card text-foreground hover:border-foreground/25'
            "
            :aria-pressed="selectedPresetId === preset.id"
            @click="selectPreset(preset.id)"
          >
            {{ preset.name }}
          </button>
          <button
            type="button"
            class="inline-flex items-center gap-1 px-2 py-0.5 text-[12px] text-primary hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
            title="还原当前案例源码"
            @click="resetCurrentPreset"
          >
            <RotateCcw class="size-3" aria-hidden="true" />
            恢复默认
          </button>
        </div>

        <!-- 播放控制器（唯一实心蓝主按钮） -->
        <div class="flex flex-wrap items-center gap-1" role="group" aria-label="指令单步调试控制">
          <Button
            type="button"
            size="xs"
            variant="outline"
            :disabled="stepCursor <= 0"
            aria-label="归零到第 0 步"
            @click="
              stopPlayback();
              setStep(0);
            "
          >
            第 0 步
          </Button>
          <Button
            type="button"
            size="icon"
            variant="outline"
            class="size-7"
            :disabled="stepCursor <= 0"
            aria-label="上一条指令"
            @click="
              stopPlayback();
              setStep(stepCursor - 1);
            "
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
            {{ playing ? "暂停" : "单步播放" }}
          </Button>
          <Button
            type="button"
            size="icon"
            variant="outline"
            class="size-7"
            :disabled="stepCursor >= totalSteps"
            aria-label="下一条指令"
            @click="
              stopPlayback();
              setStep(stepCursor + 1);
            "
          >
            <ChevronRight class="size-3.5" />
          </Button>
          <Button
            type="button"
            size="xs"
            variant="outline"
            :disabled="stepCursor >= totalSteps"
            aria-label="全部执行"
            @click="
              stopPlayback();
              setStep(totalSteps);
            "
          >
            <SkipForward class="size-3" />
            全部执行
          </Button>
          <span class="ml-1 text-[12px] font-semibold tabular-nums text-foreground">
            {{ stepCursor }} / {{ totalSteps }}
          </span>
        </div>
      </div>

      <div
        class="flex flex-wrap items-baseline justify-between gap-2 border-t border-foreground/[0.06] pt-1.5 text-[12px] text-muted-foreground"
      >
        <span v-if="customSnippetBanner" class="font-semibold text-primary">
          {{ customSnippetBanner }}
        </span>
        <span v-else-if="activePreset">
          {{ activePreset.tagline }}
        </span>
        <span v-if="activePreset" class="text-[11px] text-apple-ink-48">
          {{ activePreset.highlights.join(" · ") }}
        </span>
      </div>
    </section>

    <!-- 三栏主调试区 -->
    <div
      class="grid min-h-0 flex-1 gap-3 lg:grid-cols-[minmax(270px,325px)_minmax(340px,1fr)_minmax(245px,290px)]"
    >
      <!-- 左栏：指令列表 / 源码编辑器 -->
      <section
        class="flex min-h-0 flex-col overflow-hidden rounded-lg border border-foreground/[0.08] bg-card max-lg:min-h-[380px]"
      >
        <div
          class="flex items-center justify-between gap-2 border-b border-foreground/[0.06] px-3 py-2"
        >
          <div
            class="inline-flex items-center rounded-full bg-muted p-0.5"
            role="group"
            aria-label="指令面板模式"
          >
            <button
              type="button"
              class="inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-[12px] transition-all duration-150 focus-visible:outline-2 focus-visible:outline-ring"
              :class="
                leftMode === 'step'
                  ? 'bg-card font-semibold text-foreground ring-1 ring-foreground/[0.06]'
                  : 'text-muted-foreground hover:text-foreground'
              "
              @click="leftMode = 'step'"
            >
              <ListOrdered class="size-3.5" aria-hidden="true" />
              单步指令 ({{ totalSteps }})
            </button>
            <button
              type="button"
              class="inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-[12px] transition-all duration-150 focus-visible:outline-2 focus-visible:outline-ring"
              :class="
                leftMode === 'edit'
                  ? 'bg-card font-semibold text-foreground ring-1 ring-foreground/[0.06]'
                  : 'text-muted-foreground hover:text-foreground'
              "
              @click="leftMode = 'edit'"
            >
              <Code2 class="size-3.5" aria-hidden="true" />
              编辑源码
            </button>
          </div>
          <span class="text-[11px] text-muted-foreground">后缀语法</span>
        </div>

        <div
          v-if="leftMode === 'step'"
          class="min-h-0 flex-1 overflow-y-auto overscroll-contain p-2 max-lg:max-h-[45dvh] max-lg:overscroll-y-auto"
        >
          <ol class="space-y-1">
            <li v-for="ins in currentEvaluation.instructions" :key="ins.index">
              <button
                type="button"
                class="flex w-full items-start gap-2 rounded-sm border-l-2 px-2 py-1.5 text-left transition-colors focus-visible:outline-2 focus-visible:outline-ring"
                :class="[
                  ins.index === stepCursor - 1
                    ? 'border-l-primary bg-primary/[0.08] text-foreground'
                    : ins.index < stepCursor
                      ? 'border-l-transparent bg-background/60 text-foreground hover:bg-muted/70'
                      : 'border-l-transparent text-muted-foreground opacity-55 hover:bg-muted/40 hover:opacity-85',
                ]"
                @click="
                  stopPlayback();
                  setStep(ins.index + 1);
                "
              >
                <span class="w-4 shrink-0 pt-0.5 text-[11px] tabular-nums text-muted-foreground">
                  {{ ins.index + 1 }}
                </span>
                <div class="min-w-0 flex-1" :style="{ paddingLeft: `${ins.depthBefore * 8}px` }">
                  <div class="flex flex-wrap items-center gap-1.5 font-mono text-[12px]">
                    <span class="break-all">{{ ins.operands.map((o) => o.raw).join(" ") }}</span>
                    <span class="rounded-xs bg-primary/12 px-1.5 font-semibold text-primary">
                      {{ ins.operator }}
                    </span>
                  </div>
                  <div class="mt-0.5 text-[11px] text-muted-foreground">
                    {{ ins.comment }}
                  </div>
                </div>
              </button>
            </li>
          </ol>
        </div>

        <div v-else class="flex min-h-0 flex-1 flex-col gap-2.5 p-3">
          <label for="stream-lab-editor" class="text-[12px] text-muted-foreground">
            直接修改下方指令并观察右侧白纸实时渲染：
          </label>
          <textarea
            id="stream-lab-editor"
            v-model="codeText"
            spellcheck="false"
            class="min-h-0 w-full flex-1 resize-none rounded-md bg-[#1d1d1f] p-3 font-mono text-[12px] leading-relaxed text-[#f5f5f7] focus-visible:outline-2 focus-visible:outline-ring dark:bg-[#141416] dark:ring-1 dark:ring-white/[0.08] max-lg:min-h-[300px]"
            @input="
              stopPlayback();
              stepCursor = evaluateContentStream(codeText).instructions.length;
            "
          />
          <div
            v-if="currentEvaluation.warnings.length > 0"
            class="space-y-1 rounded-md border border-amber-500/30 bg-amber-50/80 p-2 text-[11px] text-amber-900 dark:bg-amber-500/10 dark:text-amber-200"
          >
            <div class="flex items-center gap-1.5 font-semibold">
              <AlertTriangle class="size-3.5" />
              解析提示
            </div>
            <p v-for="(w, i) in currentEvaluation.warnings" :key="i">{{ w }}</p>
          </div>
        </div>
      </section>

      <!-- 中栏：SVG PDF 纸面展台 -->
      <section
        class="flex min-h-0 flex-col gap-2 rounded-lg border border-foreground/[0.08] bg-card p-3.5 max-lg:min-h-[380px]"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex flex-wrap items-center gap-3 text-[12px]">
            <label class="inline-flex cursor-pointer items-center gap-1.5">
              <Switch v-model="showGrid" aria-label="显示 pt 坐标网格" />
              <span>网格</span>
            </label>
            <label class="inline-flex cursor-pointer items-center gap-1.5">
              <Switch v-model="showAxes" aria-label="显示左下角坐标轴" />
              <span>坐标轴</span>
            </label>
            <label class="inline-flex cursor-pointer items-center gap-1.5">
              <Switch v-model="showPendingPath" aria-label="显示构建中但尚未落墨的路径" />
              <span>待绘制路径</span>
            </label>
            <label class="inline-flex cursor-pointer items-center gap-1.5">
              <Switch v-model="showCrosshair" aria-label="显示坐标标尺与实时十字定位线" />
              <span>十字定位</span>
            </label>
          </div>
          <span class="text-[11px] tabular-nums text-muted-foreground">
            360 × 260 pt
            <template v-if="activeGuidePoint">
              · {{ activeGuidePoint.pinned ? "已钉住" : "光标" }} ({{
                activeGuidePoint.x.toFixed(1)
              }}, {{ activeGuidePoint.y.toFixed(1) }})
            </template>
          </span>
        </div>

        <!-- 模拟白纸画廊展台（带坐标标尺与实时十字定位） -->
        <LabPdfCanvasStage
          :max-width-px="560"
          :show-rulers="showCrosshair"
          :show-crosshair="showCrosshair"
          :anchor-point="activeAnchorPoint"
          stage-label="PDF 内容流画布与坐标标尺"
          @pointer-point="activeGuidePoint = $event"
        >
          <svg
            role="img"
            aria-label="PDF 内容流实时矢量渲染画布"
            :viewBox="`0 0 ${LAB_PAGE_WIDTH} ${LAB_PAGE_HEIGHT}`"
            class="block h-auto w-full select-none bg-white text-[#1d1d1f]"
          >
            <defs>
              <clipPath v-for="clip in currentEvaluation.clipDefs" :id="clip.id" :key="clip.id">
                <path :d="clip.d" :clip-rule="clip.fillRule" />
              </clipPath>
            </defs>

            <!-- 坐标网格 -->
            <g v-if="showGrid" stroke="#ececf1" stroke-width="0.7">
              <line
                v-for="x in xGridLines"
                :key="`gx-${x}`"
                :x1="x"
                y1="0"
                :x2="x"
                :y2="LAB_PAGE_HEIGHT"
              />
              <line
                v-for="y in yGridLines"
                :key="`gy-${y}`"
                x1="0"
                :y1="LAB_PAGE_HEIGHT - y"
                :x2="LAB_PAGE_WIDTH"
                :y2="LAB_PAGE_HEIGHT - y"
              />
            </g>

            <!-- 坐标轴提示（原点位于左下角） -->
            <g v-if="showAxes" class="text-[8px]" fill="#7a7a7a">
              <line
                x1="2"
                :y1="LAB_PAGE_HEIGHT - 2"
                :x2="LAB_PAGE_WIDTH - 6"
                :y2="LAB_PAGE_HEIGHT - 2"
                stroke="#b0b0b8"
                stroke-width="1"
              />
              <line
                x1="2"
                :y1="LAB_PAGE_HEIGHT - 2"
                x2="2"
                y2="6"
                stroke="#b0b0b8"
                stroke-width="1"
              />
              <text x="6" :y="LAB_PAGE_HEIGHT - 6">(0, 0) 原点</text>
              <text v-for="x in xGridLines" :key="`lx-${x}`" :x="x + 2" :y="LAB_PAGE_HEIGHT - 5">
                {{ x }}
              </text>
              <text v-for="y in yGridLines" :key="`ly-${y}`" x="5" :y="LAB_PAGE_HEIGHT - y - 3">
                {{ y }}
              </text>
            </g>

            <!-- 已提交绘制图元 -->
            <g v-for="prim in currentEvaluation.primitives" :key="prim.id">
              <path
                v-if="prim.kind === 'path'"
                :d="prim.d"
                :fill="prim.fill ?? 'none'"
                :fill-rule="prim.fillRule"
                :stroke="prim.stroke ?? 'none'"
                :stroke-width="prim.strokeWidth"
                :stroke-linecap="prim.lineCap"
                :stroke-linejoin="prim.lineJoin"
                :stroke-dasharray="prim.dashArray"
                :stroke-dashoffset="prim.dashOffset"
                :clip-path="buildClipWrapperProps(prim.clipIds)"
              />
              <g
                v-else
                :clip-path="buildClipWrapperProps(prim.clipIds)"
                :transform="`translate(${fmtNum(prim.svgX)} ${fmtNum(prim.svgY)})`"
              >
                <text
                  x="0"
                  y="0"
                  :transform="prim.svgMatrix"
                  :font-size="prim.fontSize"
                  font-family="Helvetica, Arial, sans-serif"
                  :fill="prim.fill ?? 'none'"
                  :stroke="prim.stroke ?? 'none'"
                  :stroke-width="prim.strokeWidth"
                >
                  {{ prim.text }}
                </text>
              </g>
            </g>

            <!-- 处于构建阶段但尚未调用 S/f/B/n 的路径虚线预览 -->
            <g v-if="showPendingPath && currentEvaluation.pendingPathD">
              <path
                :d="currentEvaluation.pendingPathD"
                fill="none"
                stroke="#0066cc"
                stroke-width="1.4"
                stroke-dasharray="4 3"
              />
              <circle
                v-for="(pt, idx) in currentEvaluation.pendingPoints"
                :key="idx"
                :cx="pt.x"
                :cy="pt.y"
                r="2.4"
                fill="#0066cc"
              />
            </g>
          </svg>
        </LabPdfCanvasStage>

        <p class="text-[11px] leading-snug text-muted-foreground">
          在 PDF 中
          <code class="font-mono text-foreground">m / l / re / c</code> 只在内存中构建路径轮廓，遇到
          <code class="font-mono text-foreground">S / f / f* / B</code>
          才落墨成图；移动光标实时十字测距，点击纸面可钉住参考坐标。
        </p>
      </section>

      <!-- 右栏：统一卡片内部发丝分隔，消除套娃 -->
      <aside
        class="flex min-h-0 flex-col divide-y divide-foreground/[0.06] overflow-y-auto overscroll-contain rounded-lg border border-foreground/[0.08] bg-card p-3.5"
      >
        <div class="space-y-1.5 pb-2.5">
          <div class="flex items-center justify-between gap-2">
            <h2 class="font-display text-[14px] font-semibold tracking-[-0.015em] text-foreground">
              图形状态监视器
            </h2>
            <span v-if="activeInstruction" class="text-[11px] font-semibold text-primary">
              {{ categoryBadgeText(activeInstruction.category) }}
            </span>
          </div>
          <p
            aria-live="polite"
            class="border-l-2 border-l-primary pl-2.5 text-[12px] leading-snug text-apple-ink-80"
          >
            {{ currentEvaluation.lastNote }}
          </p>
        </div>

        <!-- 栈深度指示 -->
        <div class="space-y-1.5 py-2.5">
          <div class="flex items-center justify-between text-[12px]">
            <span class="font-semibold text-foreground">图形状态栈（q / Q）</span>
            <span class="tabular-nums text-muted-foreground">
              深度 {{ currentEvaluation.stateStack.length }}
            </span>
          </div>
          <div
            v-if="currentEvaluation.stateStack.length === 0"
            class="text-[12px] text-muted-foreground"
          >
            栈空（处于根图形状态）
          </div>
          <div v-else class="flex flex-col-reverse gap-1">
            <div
              v-for="(saved, idx) in currentEvaluation.stateStack"
              :key="idx"
              class="flex items-center justify-between rounded-sm bg-background/70 px-2.5 py-1 text-[11px]"
            >
              <span class="font-semibold text-foreground">压栈层 #{{ idx + 1 }}</span>
              <span class="font-mono tabular-nums text-muted-foreground">
                线宽 {{ fmtNum(saved.lineWidth) }} · 裁剪 {{ saved.clipPaths.length }}
              </span>
            </div>
          </div>
        </div>

        <!-- CTM 3x3 -->
        <div class="space-y-1.5 py-2.5">
          <div class="text-[12px] font-semibold text-foreground">当前变换矩阵 CTM</div>
          <div class="grid grid-cols-3 gap-1 text-center font-mono text-[11px] tabular-nums">
            <div class="rounded-xs bg-background/80 py-0.5">
              {{ fmtNum(currentEvaluation.state.ctm[0]) }}
            </div>
            <div class="rounded-xs bg-background/80 py-0.5">
              {{ fmtNum(currentEvaluation.state.ctm[1]) }}
            </div>
            <div class="rounded-xs bg-muted/50 py-0.5 text-muted-foreground">0</div>
            <div class="rounded-xs bg-background/80 py-0.5">
              {{ fmtNum(currentEvaluation.state.ctm[2]) }}
            </div>
            <div class="rounded-xs bg-background/80 py-0.5">
              {{ fmtNum(currentEvaluation.state.ctm[3]) }}
            </div>
            <div class="rounded-xs bg-muted/50 py-0.5 text-muted-foreground">0</div>
            <div class="rounded-xs bg-background/80 py-0.5 font-semibold text-primary">
              {{ fmtNum(currentEvaluation.state.ctm[4]) }}
            </div>
            <div class="rounded-xs bg-background/80 py-0.5 font-semibold text-primary">
              {{ fmtNum(currentEvaluation.state.ctm[5]) }}
            </div>
            <div class="rounded-xs bg-muted/50 py-0.5 text-muted-foreground">1</div>
          </div>
        </div>

        <!-- 色彩与画笔属性 -->
        <dl class="space-y-1.5 pt-2.5 text-[12px]">
          <div class="flex items-center justify-between gap-2">
            <dt class="text-muted-foreground">填充色</dt>
            <dd class="flex items-center gap-1.5 font-mono text-[11px]">
              <span
                class="size-3.5 rounded-xs border border-foreground/20"
                :style="{ backgroundColor: currentEvaluation.state.fillCss }"
                aria-hidden="true"
              />
              {{ currentEvaluation.state.fillColor }}
            </dd>
          </div>
          <div class="flex items-center justify-between gap-2">
            <dt class="text-muted-foreground">描边色</dt>
            <dd class="flex items-center gap-1.5 font-mono text-[11px]">
              <span
                class="size-3.5 rounded-xs border border-foreground/20"
                :style="{ backgroundColor: currentEvaluation.state.strokeCss }"
                aria-hidden="true"
              />
              {{ currentEvaluation.state.strokeColor }}
            </dd>
          </div>
          <div class="flex items-center justify-between gap-2">
            <dt class="text-muted-foreground">线宽 / 虚线</dt>
            <dd class="font-mono text-[11px] tabular-nums">
              {{ fmtNum(currentEvaluation.state.lineWidth) }} pt ·
              {{
                currentEvaluation.state.dashArray.length > 0
                  ? `[${currentEvaluation.state.dashArray.join(" ")}]`
                  : "实线"
              }}
            </dd>
          </div>
          <div class="flex items-center justify-between gap-2">
            <dt class="text-muted-foreground">激活裁剪区</dt>
            <dd class="tabular-nums">{{ currentEvaluation.state.clipPaths.length }} 个</dd>
          </div>
          <div class="flex items-center justify-between gap-2">
            <dt class="text-muted-foreground">待落墨路径</dt>
            <dd class="tabular-nums">
              {{ currentEvaluation.pendingSubpathCount > 0 ? "构建中" : "空" }}
            </dd>
          </div>
          <div class="flex items-center justify-between gap-2">
            <dt class="text-muted-foreground">文本块 / 字体</dt>
            <dd class="font-mono text-[11px]">
              {{ currentEvaluation.inTextObject ? "BT 内部" : "外部" }} ·
              {{ currentEvaluation.state.fontName }}
              {{ fmtNum(currentEvaluation.state.fontSize) }}pt
            </dd>
          </div>
        </dl>
      </aside>
    </div>
  </div>
</template>
