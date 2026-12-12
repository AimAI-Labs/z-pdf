<script setup lang="ts">
import { ArrowLeftRight, RotateCcw } from "@lucide/vue";
import { computed, ref } from "vue";
import { Switch } from "@/components/ui/switch";
import {
  applyMatrixToPoint,
  fmtNum,
  invertMatrix,
  LAB_PAGE_HEIGHT,
  LAB_PAGE_WIDTH,
  type Matrix2D,
  multiplyMatrix,
  pdfMatrixToSvgTransform,
  pdfPointToSvg,
} from "../engine/contentStreamInterpreter";
import LabPdfCanvasStage, {
  type CanvasAnchorPoint,
  type CanvasGuidePoint,
} from "./LabPdfCanvasStage.vue";

type CombineOrder = "T_THEN_R" | "R_THEN_T";
type PresetId = "reset" | "stamp" | "mirror-x" | "screen-y-flip" | "skew" | "";

const tx = ref(120);
const ty = ref(80);
const angleDeg = ref(15);
const sx = ref(1);
const sy = ref(1);
const skewDeg = ref(0);
const combineOrder = ref<CombineOrder>("T_THEN_R");
const activePreset = ref<PresetId>("stamp");

const hoveredMatrixCell = ref<number | null>(null);
const guidePoint = ref<CanvasGuidePoint | null>(null);
const showCrosshair = ref(true);

function degToRad(deg: number): number {
  return (deg * Math.PI) / 180;
}

const ctm = computed<Matrix2D>(() => {
  const rad = degToRad(angleDeg.value);
  const cos = Math.cos(rad);
  const sin = Math.sin(rad);
  const tanSkew = Math.tan(degToRad(skewDeg.value));

  const translateM: Matrix2D = [1, 0, 0, 1, tx.value, ty.value];
  const rotateM: Matrix2D = [cos, sin, -sin, cos, 0, 0];
  const scaleSkewM: Matrix2D = [sx.value, 0, tanSkew * sx.value, sy.value, 0, 0];

  if (combineOrder.value === "T_THEN_R") {
    // 用户直觉“先移动原点再旋转缩放”对应行向量左乘顺序：scaleSkew × rotate × translate
    return multiplyMatrix(scaleSkewM, multiplyMatrix(rotateM, translateM));
  }
  // “先旋转缩放再平移”：translate × scaleSkew × rotate
  return multiplyMatrix(translateM, multiplyMatrix(scaleSkewM, rotateM));
});

const inverseCtm = computed(() => invertMatrix(ctm.value));

const cmCommandText = computed(() => `${ctm.value.map((v) => fmtNum(v)).join(" ")} cm`);

function transformPt(x: number, y: number) {
  const pdf = applyMatrixToPoint(ctm.value, x, y);
  return pdfPointToSvg(pdf.x, pdf.y);
}

// 绘制 76x48 pt 参考印章矩形与局部坐标轴
const stampCornerPoints = computed(() => {
  const p1 = transformPt(0, 0);
  const p2 = transformPt(76, 0);
  const p3 = transformPt(76, 48);
  const p4 = transformPt(0, 48);
  return `${fmtNum(p1.x)},${fmtNum(p1.y)} ${fmtNum(p2.x)},${fmtNum(p2.y)} ${fmtNum(p3.x)},${fmtNum(p3.y)} ${fmtNum(p4.x)},${fmtNum(p4.y)}`;
});

const localOriginSvg = computed(() => transformPt(0, 0));
const localXAxisEndSvg = computed(() => transformPt(95, 0));
const localYAxisEndSvg = computed(() => transformPt(0, 68));
const textAnchorSvg = computed(() => transformPt(10, 18));
const textSvgMatrix = computed(() => pdfMatrixToSvgTransform(ctm.value));

const ctmOriginAnchor = computed<CanvasAnchorPoint>(() => {
  const origin = applyMatrixToPoint(ctm.value, 0, 0);
  return {
    x: origin.x,
    y: origin.y,
    label: "CTM 原点",
  };
});

function formatTransformReadout(pt: { x: number; y: number }): string {
  const inv = inverseCtm.value;
  if (!inv) {
    return `PDF (${pt.x.toFixed(1)}, ${pt.y.toFixed(1)}) · 不可逆`;
  }
  const local = applyMatrixToPoint(inv, pt.x, pt.y);
  return `PDF (${pt.x.toFixed(1)}, ${pt.y.toFixed(1)}) · 局部 (${local.x.toFixed(1)}, ${local.y.toFixed(1)})`;
}

const cursorReadout = computed(() => {
  const pt = guidePoint.value;
  if (!pt) return null;
  const inv = inverseCtm.value;
  const localPt = inv ? applyMatrixToPoint(inv, pt.x, pt.y) : null;
  return {
    cssX: Math.round(pt.svgX),
    cssY: Math.round(pt.svgY),
    pdfX: pt.x,
    pdfY: pt.y,
    localPt,
    pinned: pt.pinned,
  };
});

function applyPreset(name: Exclude<PresetId, "">) {
  activePreset.value = name;
  if (name === "reset") {
    tx.value = 120;
    ty.value = 80;
    angleDeg.value = 0;
    sx.value = 1;
    sy.value = 1;
    skewDeg.value = 0;
    combineOrder.value = "T_THEN_R";
  } else if (name === "stamp") {
    tx.value = 160;
    ty.value = 100;
    angleDeg.value = 18;
    sx.value = 1.1;
    sy.value = 1.1;
    skewDeg.value = 0;
    combineOrder.value = "T_THEN_R";
  } else if (name === "mirror-x") {
    tx.value = 210;
    ty.value = 95;
    angleDeg.value = 0;
    sx.value = -1;
    sy.value = 1;
    skewDeg.value = 0;
    combineOrder.value = "T_THEN_R";
  } else if (name === "screen-y-flip") {
    // 典型场景：将浏览器/HTML 左上角原点坐标系翻转成 PDF 坐标系
    tx.value = 40;
    ty.value = 220;
    angleDeg.value = 0;
    sx.value = 1;
    sy.value = -1;
    skewDeg.value = 0;
    combineOrder.value = "T_THEN_R";
  } else {
    tx.value = 110;
    ty.value = 85;
    angleDeg.value = 0;
    sx.value = 1.15;
    sy.value = 1;
    skewDeg.value = 24;
    combineOrder.value = "T_THEN_R";
  }
}

const presets: ReadonlyArray<{ id: Exclude<PresetId, "">; label: string }> = [
  { id: "reset", label: "标准归位" },
  { id: "stamp", label: "18° 倾斜盖章" },
  { id: "mirror-x", label: "水平镜像 (sx = -1)" },
  { id: "screen-y-flip", label: "倒立镜像 (sy = -1)" },
  { id: "skew", label: "斜切仿射" },
];

const matrixHints: readonly string[] = [
  "a：X 轴水平缩放 / cosθ",
  "b：X 轴垂直倾斜 / sinθ",
  "0（仿射固定列）",
  "c：Y 轴水平倾斜 / -sinθ",
  "d：Y 轴垂直缩放 / cosθ",
  "0（仿射固定列）",
  "e：水平平移 tx (pt)",
  "f：垂直平移 ty (pt)",
  "1（齐次坐标常量）",
];
</script>

<template>
  <div class="flex flex-col gap-5 sm:gap-6">
    <!-- 顶部快捷场景胶囊 + 矩阵顺序 Segmented Control -->
    <section
      class="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-foreground/[0.08] bg-card p-5 sm:p-6"
    >
      <div class="flex flex-wrap items-center gap-2" role="group" aria-label="CTM 矩阵预设场景">
        <button
          v-for="preset in presets"
          :key="preset.id"
          type="button"
          class="inline-flex items-center gap-1.5 rounded-full border px-3.5 py-1.5 text-[13px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
          :class="
            activePreset === preset.id
              ? 'border-primary bg-primary/[0.06] font-semibold text-primary ring-1 ring-primary'
              : 'border-foreground/[0.12] bg-card text-foreground hover:border-foreground/25'
          "
          :aria-pressed="activePreset === preset.id"
          @click="applyPreset(preset.id)"
        >
          <RotateCcw v-if="preset.id === 'reset'" class="size-3.5" aria-hidden="true" />
          {{ preset.label }}
        </button>
      </div>

      <div class="flex flex-wrap items-center gap-2.5">
        <span class="text-[12px] text-muted-foreground">矩阵相乘顺序</span>
        <div
          class="inline-flex items-center rounded-full bg-muted p-1"
          role="group"
          aria-label="矩阵组合顺序"
        >
          <button
            type="button"
            class="rounded-full px-3 py-1 text-[12px] transition-all duration-150 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              combineOrder === 'T_THEN_R'
                ? 'bg-card font-semibold text-foreground ring-1 ring-foreground/[0.06]'
                : 'text-muted-foreground hover:text-foreground'
            "
            :aria-pressed="combineOrder === 'T_THEN_R'"
            @click="combineOrder = 'T_THEN_R'"
          >
            先平移 → 再旋转 (原地)
          </button>
          <button
            type="button"
            class="inline-flex items-center gap-1 rounded-full px-3 py-1 text-[12px] transition-all duration-150 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              combineOrder === 'R_THEN_T'
                ? 'bg-card font-semibold text-foreground ring-1 ring-foreground/[0.06]'
                : 'text-muted-foreground hover:text-foreground'
            "
            :aria-pressed="combineOrder === 'R_THEN_T'"
            @click="combineOrder = 'R_THEN_T'"
          >
            <ArrowLeftRight class="size-3" aria-hidden="true" />
            先旋转 → 再平移 (公转)
          </button>
        </div>
      </div>
    </section>

    <div class="grid gap-5 lg:grid-cols-[minmax(310px,375px)_1fr]">
      <!-- 左侧滑块控制与 3x3 矩阵解析 -->
      <section
        class="flex flex-col gap-5 rounded-lg border border-foreground/[0.08] bg-card p-5 sm:p-6"
      >
        <h2 class="font-display text-[17px] font-semibold tracking-[-0.018em] text-foreground">
          调整 CTM 变换参数
        </h2>

        <div class="space-y-4 text-[13px]">
          <div class="space-y-1.5">
            <div class="flex justify-between">
              <label for="ctm-tx" class="text-foreground">水平平移 tx (e)</label>
              <span class="font-mono font-semibold tabular-nums text-primary">{{ tx }} pt</span>
            </div>
            <input
              id="ctm-tx"
              v-model.number="tx"
              type="range"
              min="-40"
              max="260"
              step="1"
              class="apple-slider w-full"
              @input="activePreset = ''"
            />
          </div>

          <div class="space-y-1.5">
            <div class="flex justify-between">
              <label for="ctm-ty" class="text-foreground">垂直平移 ty (f)</label>
              <span class="font-mono font-semibold tabular-nums text-primary">{{ ty }} pt</span>
            </div>
            <input
              id="ctm-ty"
              v-model.number="ty"
              type="range"
              min="-40"
              max="220"
              step="1"
              class="apple-slider w-full"
              @input="activePreset = ''"
            />
          </div>

          <div class="space-y-1.5">
            <div class="flex justify-between">
              <label for="ctm-angle" class="text-foreground">逆时针旋转角 θ</label>
              <span class="font-mono font-semibold tabular-nums text-primary">{{ angleDeg }}°</span>
            </div>
            <input
              id="ctm-angle"
              v-model.number="angleDeg"
              type="range"
              min="-180"
              max="180"
              step="1"
              class="apple-slider w-full"
              @input="activePreset = ''"
            />
          </div>

          <div class="grid grid-cols-2 gap-4">
            <div class="space-y-1.5">
              <div class="flex justify-between">
                <label for="ctm-sx" class="text-foreground">水平缩放 sx</label>
                <span class="font-mono font-semibold tabular-nums text-primary">{{
                  sx.toFixed(2)
                }}</span>
              </div>
              <input
                id="ctm-sx"
                v-model.number="sx"
                type="range"
                min="-1.5"
                max="2"
                step="0.05"
                class="apple-slider w-full"
                @input="activePreset = ''"
              />
            </div>
            <div class="space-y-1.5">
              <div class="flex justify-between">
                <label for="ctm-sy" class="text-foreground">垂直缩放 sy</label>
                <span class="font-mono font-semibold tabular-nums text-primary">{{
                  sy.toFixed(2)
                }}</span>
              </div>
              <input
                id="ctm-sy"
                v-model.number="sy"
                type="range"
                min="-1.5"
                max="2"
                step="0.05"
                class="apple-slider w-full"
                @input="activePreset = ''"
              />
            </div>
          </div>

          <div class="space-y-1.5">
            <div class="flex justify-between">
              <label for="ctm-skew" class="text-foreground">X 轴斜切角 skew</label>
              <span class="font-mono font-semibold tabular-nums text-primary">{{ skewDeg }}°</span>
            </div>
            <input
              id="ctm-skew"
              v-model.number="skewDeg"
              type="range"
              min="-45"
              max="45"
              step="1"
              class="apple-slider w-full"
              @input="activePreset = ''"
            />
          </div>
        </div>

        <!-- 实时生成的 cm 指令（Near-Black Code Tile） -->
        <div
          class="space-y-1.5 rounded-md bg-[#1d1d1f] p-3.5 text-[#f5f5f7] dark:bg-[#141416] dark:ring-1 dark:ring-white/[0.08]"
        >
          <div class="text-[11px] text-[#cccccc]">等价 PDF 内容流指令</div>
          <code class="block break-all font-mono text-[12px] font-semibold text-[#2997ff]">
            {{ cmCommandText }}
          </code>
        </div>

        <!-- 3x3 矩阵交互读数 -->
        <div class="space-y-2 border-t border-foreground/[0.06] pt-4">
          <div class="flex items-center justify-between text-[12px]">
            <span class="font-semibold text-foreground">3×3 齐次仿射矩阵</span>
            <span class="text-[11px] text-muted-foreground">悬停格子看参数含义</span>
          </div>
          <div class="grid grid-cols-3 gap-1.5 text-center font-mono text-[12px] tabular-nums">
            <div
              v-for="(val, idx) in [
                fmtNum(ctm[0]),
                fmtNum(ctm[1]),
                '0',
                fmtNum(ctm[2]),
                fmtNum(ctm[3]),
                '0',
                fmtNum(ctm[4]),
                fmtNum(ctm[5]),
                '1',
              ]"
              :key="idx"
              class="cursor-default rounded-xs border px-2 py-1.5 transition-colors"
              :class="
                hoveredMatrixCell === idx
                  ? 'border-primary bg-primary/[0.08] font-semibold text-primary'
                  : 'border-foreground/[0.08] bg-background/70 text-foreground'
              "
              @mouseenter="hoveredMatrixCell = idx"
              @mouseleave="hoveredMatrixCell = null"
            >
              {{ val }}
            </div>
          </div>
          <p class="min-h-5 text-[12px] text-muted-foreground">
            {{
              hoveredMatrixCell !== null
                ? matrixHints[hoveredMatrixCell]
                : "PDF 行向量计算：[x' y' 1] = [x y 1] × CTM"
            }}
          </p>
        </div>
      </section>

      <!-- 右侧白纸展台 + 三坐标系实时换算 -->
      <section
        class="flex flex-col justify-between gap-4 rounded-lg border border-foreground/[0.08] bg-card p-5 sm:p-6"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <h2 class="font-display text-[17px] font-semibold tracking-[-0.018em] text-foreground">
            全局页面空间 vs 变换后局部坐标系
          </h2>
          <div class="flex flex-wrap items-center gap-3 text-[12px] text-muted-foreground">
            <span class="inline-flex items-center gap-1.5">
              <span
                class="size-2.5 rounded-xs border border-dashed border-[#7a7a7a]"
                aria-hidden="true"
              />
              原始 (0, 0) 位置
            </span>
            <span class="inline-flex items-center gap-1.5">
              <span class="h-0.5 w-3 bg-[#d70015]" aria-hidden="true" />
              局部 X' 轴
            </span>
            <span class="inline-flex items-center gap-1.5">
              <span class="h-0.5 w-3 bg-[#0066cc]" aria-hidden="true" />
              局部 Y' 轴
            </span>
            <label class="inline-flex cursor-pointer items-center gap-1.5 text-foreground">
              <Switch v-model="showCrosshair" aria-label="显示坐标标尺与十字定位" />
              <span>标尺与十字定位</span>
            </label>
          </div>
        </div>

        <LabPdfCanvasStage
          max-width-class="max-w-[580px]"
          :show-rulers="showCrosshair"
          :show-crosshair="showCrosshair"
          :anchor-point="ctmOriginAnchor"
          :format-readout="formatTransformReadout"
          stage-label="PDF CTM 变换画布与坐标标尺"
          @pointer-point="guidePoint = $event"
        >
          <svg
            role="img"
            aria-label="PDF CTM 仿射变换与局部坐标轴可视化画布"
            :viewBox="`0 0 ${LAB_PAGE_WIDTH} ${LAB_PAGE_HEIGHT}`"
            class="block h-auto w-full select-none bg-white text-[#1d1d1f]"
          >
            <!-- 全局网格 -->
            <g stroke="#ececf1" stroke-width="0.7">
              <line
                v-for="x in [60, 120, 180, 240, 300]"
                :key="`gx-${x}`"
                :x1="x"
                y1="0"
                :x2="x"
                :y2="LAB_PAGE_HEIGHT"
              />
              <line
                v-for="y in [60, 120, 180, 240]"
                :key="`gy-${y}`"
                x1="0"
                :y1="LAB_PAGE_HEIGHT - y"
                :x2="LAB_PAGE_WIDTH"
                :y2="LAB_PAGE_HEIGHT - y"
              />
            </g>

            <!-- 原始参考轮廓（在全局原点 0,0 绘制的 76x48 矩形） -->
            <g>
              <rect
                x="0"
                :y="LAB_PAGE_HEIGHT - 48"
                width="76"
                height="48"
                fill="none"
                stroke="#98989d"
                stroke-width="1"
                stroke-dasharray="3 3"
              />
              <text
                x="6"
                :y="LAB_PAGE_HEIGHT - 16"
                font-size="9"
                fill="#7a7a7a"
                font-family="Helvetica, Arial, sans-serif"
              >
                Origin Box
              </text>
            </g>

            <!-- 变换后的图形实体 -->
            <polygon
              :points="stampCornerPoints"
              fill="rgba(0, 102, 204, 0.12)"
              stroke="#0066cc"
              stroke-width="1.8"
            />
            <g :transform="`translate(${fmtNum(textAnchorSvg.x)} ${fmtNum(textAnchorSvg.y)})`">
              <text
                x="0"
                y="0"
                :transform="textSvgMatrix"
                font-size="13"
                font-weight="600"
                fill="#0066cc"
                font-family="Helvetica, Arial, sans-serif"
              >
                PDF Box
              </text>
            </g>

            <!-- 局部坐标轴 X'（红）与 Y'（蓝） -->
            <line
              :x1="localOriginSvg.x"
              :y1="localOriginSvg.y"
              :x2="localXAxisEndSvg.x"
              :y2="localXAxisEndSvg.y"
              stroke="#d70015"
              stroke-width="1.8"
            />
            <text
              :x="localXAxisEndSvg.x + 4"
              :y="localXAxisEndSvg.y + 3"
              font-size="9"
              font-weight="600"
              fill="#d70015"
            >
              X'
            </text>

            <line
              :x1="localOriginSvg.x"
              :y1="localOriginSvg.y"
              :x2="localYAxisEndSvg.x"
              :y2="localYAxisEndSvg.y"
              stroke="#0066cc"
              stroke-width="1.8"
            />
            <text
              :x="localYAxisEndSvg.x + 4"
              :y="localYAxisEndSvg.y - 2"
              font-size="9"
              font-weight="600"
              fill="#0066cc"
            >
              Y'
            </text>
            <circle :cx="localOriginSvg.x" :cy="localOriginSvg.y" r="3" fill="#1d1d1f" />
          </svg>
        </LabPdfCanvasStage>

        <!-- 三坐标实时换算条（无冗余外框，发丝分割） -->
        <div
          class="grid divide-y divide-foreground/[0.08] rounded-md bg-background/70 text-[12px] sm:grid-cols-3 sm:divide-x sm:divide-y-0"
        >
          <div class="px-3.5 py-2.5">
            <div class="text-[11px] text-muted-foreground">
              屏幕画布坐标 (左上原点{{ cursorReadout?.pinned ? " · 已钉住" : "" }})
            </div>
            <div class="mt-0.5 font-mono font-semibold tabular-nums text-foreground">
              {{
                cursorReadout
                  ? `(${cursorReadout.cssX}, ${cursorReadout.cssY}) px`
                  : "移动光标到纸面"
              }}
            </div>
          </div>
          <div class="px-3.5 py-2.5">
            <div class="text-[11px] text-muted-foreground">PDF 全局用户空间 (左下原点)</div>
            <div class="mt-0.5 font-mono font-semibold tabular-nums text-primary">
              {{ cursorReadout ? `(${cursorReadout.pdfX}, ${cursorReadout.pdfY}) pt` : "—" }}
            </div>
          </div>
          <div class="px-3.5 py-2.5">
            <div class="text-[11px] text-muted-foreground">CTM 局部空间坐标 (逆矩阵换算)</div>
            <div class="mt-0.5 font-mono font-semibold tabular-nums text-foreground">
              <template v-if="!inverseCtm">矩阵不可逆 (det = 0)</template>
              <template v-else-if="cursorReadout?.localPt">
                ({{ Math.round(cursorReadout.localPt.x * 10) / 10 }},
                {{ Math.round(cursorReadout.localPt.y * 10) / 10 }}) pt
              </template>
              <template v-else>—</template>
            </div>
          </div>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.apple-slider {
  appearance: none;
  height: 4px;
  border-radius: 9999px;
  background: var(--input);
  cursor: pointer;
}

.apple-slider:focus-visible {
  outline: 2px solid var(--ring);
  outline-offset: 4px;
}

.apple-slider::-webkit-slider-thumb {
  appearance: none;
  width: 18px;
  height: 18px;
  border-radius: 9999px;
  background: var(--card);
  border: 1.5px solid var(--primary);
  box-shadow: 0 1px 3px rgb(0 0 0 / 16%);
  transition: transform 140ms ease-out;
}

.apple-slider::-webkit-slider-thumb:hover {
  transform: scale(1.08);
}

.apple-slider::-webkit-slider-thumb:active {
  transform: scale(0.96);
}

.apple-slider::-moz-range-thumb {
  width: 18px;
  height: 18px;
  border-radius: 9999px;
  background: var(--card);
  border: 1.5px solid var(--primary);
  box-shadow: 0 1px 3px rgb(0 0 0 / 16%);
  transition: transform 140ms ease-out;
}

@media (prefers-reduced-motion: reduce) {
  .apple-slider::-webkit-slider-thumb,
  .apple-slider::-moz-range-thumb {
    transition: none;
  }

  .apple-slider::-webkit-slider-thumb:hover,
  .apple-slider::-webkit-slider-thumb:active {
    transform: none;
  }
}
</style>
