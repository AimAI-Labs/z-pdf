<script setup lang="ts">
import { ArrowLeftRight, RotateCcw } from "@lucide/vue";
import { computed, ref } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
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

type CombineOrder = "T_THEN_R" | "R_THEN_T";

const tx = ref(120);
const ty = ref(80);
const angleDeg = ref(15);
const sx = ref(1);
const sy = ref(1);
const skewDeg = ref(0);
const combineOrder = ref<CombineOrder>("T_THEN_R");

const hoveredMatrixCell = ref<number | null>(null);
const cursorSvg = ref<{ x: number; y: number } | null>(null);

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

const cursorReadout = computed(() => {
  if (!cursorSvg.value) return null;
  const cssX = Math.round(cursorSvg.value.x);
  const cssY = Math.round(cursorSvg.value.y);
  const pdfX = cursorSvg.value.x;
  const pdfY = LAB_PAGE_HEIGHT - cursorSvg.value.y;
  const inv = inverseCtm.value;
  const localPt = inv ? applyMatrixToPoint(inv, pdfX, pdfY) : null;
  return {
    cssX,
    cssY,
    pdfX: Math.round(pdfX * 10) / 10,
    pdfY: Math.round(pdfY * 10) / 10,
    localPt,
  };
});

function handleSvgMove(event: PointerEvent) {
  const svg = event.currentTarget as SVGSVGElement;
  const rect = svg.getBoundingClientRect();
  if (rect.width <= 0 || rect.height <= 0) return;
  cursorSvg.value = {
    x: ((event.clientX - rect.left) / rect.width) * LAB_PAGE_WIDTH,
    y: ((event.clientY - rect.top) / rect.height) * LAB_PAGE_HEIGHT,
  };
}

function applyPreset(name: "reset" | "stamp" | "mirror-x" | "screen-y-flip" | "skew") {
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
  <div class="flex flex-col gap-4">
    <!-- 顶部快捷场景与组合顺序开关 -->
    <section
      class="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-foreground/[0.08] bg-card px-4 py-3"
    >
      <div class="flex flex-wrap items-center gap-1.5" role="group" aria-label="CTM 矩阵预设场景">
        <Button type="button" size="sm" variant="outline" @click="applyPreset('reset')">
          <RotateCcw class="size-3.5" />
          标准归位
        </Button>
        <Button type="button" size="sm" variant="outline" @click="applyPreset('stamp')">
          18° 倾斜盖章
        </Button>
        <Button type="button" size="sm" variant="outline" @click="applyPreset('mirror-x')">
          水平镜像 (sx = -1)
        </Button>
        <Button type="button" size="sm" variant="outline" @click="applyPreset('screen-y-flip')">
          倒立镜像 (sy = -1)
        </Button>
        <Button type="button" size="sm" variant="outline" @click="applyPreset('skew')">
          斜切仿射
        </Button>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <span class="text-[12px] text-muted-foreground">矩阵相乘顺序</span>
        <Button
          type="button"
          size="sm"
          :variant="combineOrder === 'T_THEN_R' ? 'default' : 'outline'"
          @click="combineOrder = 'T_THEN_R'"
        >
          先平移 → 再旋转 (原地旋转)
        </Button>
        <Button
          type="button"
          size="sm"
          :variant="combineOrder === 'R_THEN_T' ? 'default' : 'outline'"
          @click="combineOrder = 'R_THEN_T'"
        >
          <ArrowLeftRight class="size-3.5" />
          先旋转 → 再平移 (公转绕原点)
        </Button>
      </div>
    </section>

    <div class="grid gap-4 lg:grid-cols-[minmax(310px,370px)_1fr]">
      <!-- 左侧滑块控制与 3x3 矩阵解析 -->
      <section class="flex flex-col gap-4 rounded-lg border border-foreground/[0.08] bg-card p-4">
        <h2 class="text-[14px] font-semibold text-foreground">调整 CTM 变换参数</h2>

        <div class="space-y-3 text-[12px]">
          <div class="space-y-1">
            <div class="flex justify-between">
              <label for="ctm-tx" class="font-medium text-foreground">水平平移 tx (e)</label>
              <span class="font-mono tabular-nums text-primary">{{ tx }} pt</span>
            </div>
            <input
              id="ctm-tx"
              v-model.number="tx"
              type="range"
              min="-40"
              max="260"
              step="1"
              class="w-full accent-primary"
            />
          </div>

          <div class="space-y-1">
            <div class="flex justify-between">
              <label for="ctm-ty" class="font-medium text-foreground">垂直平移 ty (f)</label>
              <span class="font-mono tabular-nums text-primary">{{ ty }} pt</span>
            </div>
            <input
              id="ctm-ty"
              v-model.number="ty"
              type="range"
              min="-40"
              max="220"
              step="1"
              class="w-full accent-primary"
            />
          </div>

          <div class="space-y-1">
            <div class="flex justify-between">
              <label for="ctm-angle" class="font-medium text-foreground">逆时针旋转角 θ</label>
              <span class="font-mono tabular-nums text-primary">{{ angleDeg }}°</span>
            </div>
            <input
              id="ctm-angle"
              v-model.number="angleDeg"
              type="range"
              min="-180"
              max="180"
              step="1"
              class="w-full accent-primary"
            />
          </div>

          <div class="grid grid-cols-2 gap-3">
            <div class="space-y-1">
              <div class="flex justify-between">
                <label for="ctm-sx" class="font-medium text-foreground">水平缩放 sx</label>
                <span class="font-mono tabular-nums text-primary">{{ sx.toFixed(2) }}</span>
              </div>
              <input
                id="ctm-sx"
                v-model.number="sx"
                type="range"
                min="-1.5"
                max="2"
                step="0.05"
                class="w-full accent-primary"
              />
            </div>
            <div class="space-y-1">
              <div class="flex justify-between">
                <label for="ctm-sy" class="font-medium text-foreground">垂直缩放 sy</label>
                <span class="font-mono tabular-nums text-primary">{{ sy.toFixed(2) }}</span>
              </div>
              <input
                id="ctm-sy"
                v-model.number="sy"
                type="range"
                min="-1.5"
                max="2"
                step="0.05"
                class="w-full accent-primary"
              />
            </div>
          </div>

          <div class="space-y-1">
            <div class="flex justify-between">
              <label for="ctm-skew" class="font-medium text-foreground">X 轴斜切角 skew</label>
              <span class="font-mono tabular-nums text-primary">{{ skewDeg }}°</span>
            </div>
            <input
              id="ctm-skew"
              v-model.number="skewDeg"
              type="range"
              min="-45"
              max="45"
              step="1"
              class="w-full accent-primary"
            />
          </div>
        </div>

        <!-- 实时生成的 cm 指令 -->
        <div class="space-y-1.5 rounded-md border border-foreground/[0.08] bg-secondary/50 p-3">
          <div class="text-[11px] font-semibold text-muted-foreground">等价 PDF 内容流指令</div>
          <code class="block break-all font-mono text-[12px] font-semibold text-primary">
            {{ cmCommandText }}
          </code>
        </div>

        <!-- 3x3 矩阵交互读数 -->
        <div class="space-y-2 rounded-md border border-foreground/[0.08] bg-background/60 p-3">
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
                  ? 'border-primary bg-primary/12 text-primary'
                  : 'border-foreground/[0.08] bg-card text-foreground'
              "
              @mouseenter="hoveredMatrixCell = idx"
              @mouseleave="hoveredMatrixCell = null"
            >
              {{ val }}
            </div>
          </div>
          <p class="min-h-5 text-[11px] text-muted-foreground">
            {{
              hoveredMatrixCell !== null
                ? matrixHints[hoveredMatrixCell]
                : "PDF 行向量计算：[x' y' 1] = [x y 1] × CTM"
            }}
          </p>
        </div>
      </section>

      <!-- 右侧白纸可视化画布 + 三坐标系实时换算 -->
      <section
        class="flex flex-col justify-between gap-3 rounded-lg border border-foreground/[0.08] bg-card p-4"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <h2 class="text-[14px] font-semibold text-foreground">
            全局页面空间 vs 变换后局部坐标系
          </h2>
          <div class="flex flex-wrap items-center gap-1.5">
            <StatusBadge>灰虚框：原始 (0, 0) 位置</StatusBadge>
            <StatusBadge tone="ok">红 X' / 蓝 Y'：当前 CTM 轴</StatusBadge>
          </div>
        </div>

        <div class="flex flex-1 items-center justify-center rounded-md bg-muted/65 p-4 sm:p-6">
          <div
            class="apple-product-shadow w-full max-w-[580px] overflow-hidden rounded-[2px] bg-white"
          >
            <svg
              role="img"
              aria-label="PDF CTM 仿射变换与局部坐标轴可视化画布"
              :viewBox="`0 0 ${LAB_PAGE_WIDTH} ${LAB_PAGE_HEIGHT}`"
              class="block h-auto w-full select-none bg-white text-[#1d1d1f]"
              @pointermove="handleSvgMove"
              @pointerleave="cursorSvg = null"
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
          </div>
        </div>

        <!-- 三坐标实时换算条 -->
        <div
          class="grid gap-2 rounded-md border border-foreground/[0.08] bg-background/70 px-3 py-2.5 text-[12px] sm:grid-cols-3"
        >
          <div>
            <div class="text-[11px] text-muted-foreground">屏幕画布坐标 (左上原点)</div>
            <div class="font-mono font-medium tabular-nums text-foreground">
              {{
                cursorReadout
                  ? `(${cursorReadout.cssX}, ${cursorReadout.cssY}) px`
                  : "移动光标到纸面"
              }}
            </div>
          </div>
          <div>
            <div class="text-[11px] text-muted-foreground">PDF 全局用户空间 (左下原点)</div>
            <div class="font-mono font-medium tabular-nums text-primary">
              {{ cursorReadout ? `(${cursorReadout.pdfX}, ${cursorReadout.pdfY}) pt` : "—" }}
            </div>
          </div>
          <div>
            <div class="text-[11px] text-muted-foreground">CTM 局部空间坐标 (逆矩阵换算)</div>
            <div class="font-mono font-medium tabular-nums text-foreground">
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
