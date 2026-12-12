<script setup lang="ts">
import {
  ArrowDown,
  ArrowUp,
  CheckCircle2,
  FileWarning,
  Plus,
  ShieldAlert,
  ShieldCheck,
  Trash2,
} from "@lucide/vue";
import { computed, ref, watch } from "vue";
import { Button } from "@/components/ui/button";
import {
  type ByteRangeDemoMode,
  type ByteRangeDemoResult,
  DEFAULT_SIGNED_CLAUSE,
  evaluateByteRangeDemo,
  FILTER_CATALOG,
  type FilterPipelineResult,
  type PdfFilterName,
  runFilterPipeline,
} from "../engine/streamFilters";

const SAMPLE_PLAIN_STREAM = `q
  0.95 0.97 1 rg 30 45 240 165 re f
  0.18 0.25 0.35 RG 2 w 30 45 240 165 re S
  BT /F1 18 Tf 48 178 Td (ZPDF Stream Filter Lab) Tj ET
  BT /F1 12 Tf 48 148 Td (ZPDF Stream Filter Lab) Tj ET
Q`;

const REPEATING_STREAM = Array.from(
  { length: 12 },
  (_, idx) => `0 0.4 0.8 RG 1 w 20 ${20 + idx * 14} m 320 ${20 + idx * 14} l S`,
).join("\n");

const plainText = ref(SAMPLE_PLAIN_STREAM);
const activeFilters = ref<PdfFilterName[]>(["FlateDecode"]);
const pipelineResult = ref<FilterPipelineResult | null>(null);

let filterToken = 0;
watch(
  [plainText, activeFilters],
  async ([text, filters]) => {
    const token = ++filterToken;
    const res = await runFilterPipeline(text, filters);
    if (token === filterToken) {
      pipelineResult.value = res;
    }
  },
  { immediate: true, deep: true },
);

function addFilter(name: PdfFilterName) {
  if (activeFilters.value.includes(name)) return;
  activeFilters.value = [...activeFilters.value, name];
}

function removeFilter(idx: number) {
  activeFilters.value = activeFilters.value.filter((_, i) => i !== idx);
}

function moveFilter(idx: number, delta: -1 | 1) {
  const nextIdx = idx + delta;
  if (nextIdx < 0 || nextIdx >= activeFilters.value.length) return;
  const copy = [...activeFilters.value];
  const [item] = copy.splice(idx, 1);
  copy.splice(nextIdx, 0, item!);
  activeFilters.value = copy;
}

const availableToAdd = computed(() =>
  FILTER_CATALOG.filter((item) => !activeFilters.value.includes(item.id)),
);

// 实验二：签章 /ByteRange 挖洞与 SHA-256 检验
const signMode = ref<ByteRangeDemoMode>("valid");
const signedClause = ref(DEFAULT_SIGNED_CLAUSE);
const byteRangeResult = ref<ByteRangeDemoResult | null>(null);

let signToken = 0;
watch(
  [signMode, signedClause],
  async ([mode, clause]) => {
    const token = ++signToken;
    const res = await evaluateByteRangeDemo(mode, clause);
    if (token === signToken) {
      byteRangeResult.value = res;
    }
  },
  { immediate: true },
);

function switchSignMode(mode: ByteRangeDemoMode) {
  signMode.value = mode;
  if (mode === "tampered") {
    signedClause.value = "Amount: RMB 9,000.00";
  } else {
    signedClause.value = DEFAULT_SIGNED_CLAUSE;
  }
}
</script>

<template>
  <div class="grid min-h-0 flex-1 gap-3 lg:grid-cols-2">
    <!-- 实验一：/Filter 过滤与编码管线 -->
    <section
      class="flex min-h-0 flex-col gap-3 overflow-y-auto overscroll-contain rounded-lg border border-foreground/[0.08] bg-card p-4"
    >
      <div class="flex flex-wrap items-start justify-between gap-2">
        <div class="min-w-0 space-y-0.5">
          <h2 class="font-display text-[15px] font-semibold tracking-[-0.015em] text-foreground">
            实验一：流过滤与编码管线（<code class="font-mono text-primary">/Filter</code> &amp;
            <code class="font-mono text-primary">/Length</code>）
          </h2>
          <p class="text-[12px] leading-snug text-muted-foreground">
            写入按选定顺序编码，PDF 读取时按
            <code class="font-mono text-foreground">/Filter</code> 数组<strong
              class="font-semibold text-foreground"
              >逆序解码</strong
            >。
          </p>
        </div>

        <div class="flex shrink-0 flex-wrap items-center gap-1.5">
          <button
            type="button"
            class="rounded-full border px-2.5 py-0.5 text-[11px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
            :class="
              plainText === SAMPLE_PLAIN_STREAM
                ? 'border-primary bg-primary/[0.06] font-semibold text-primary ring-1 ring-primary'
                : 'border-foreground/[0.12] bg-card text-foreground hover:border-foreground/25'
            "
            @click="plainText = SAMPLE_PLAIN_STREAM"
          >
            标准绘图流样本
          </button>
          <button
            type="button"
            class="rounded-full border px-2.5 py-0.5 text-[11px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
            :class="
              plainText === REPEATING_STREAM
                ? 'border-primary bg-primary/[0.06] font-semibold text-primary ring-1 ring-primary'
                : 'border-foreground/[0.12] bg-card text-foreground hover:border-foreground/25'
            "
            @click="plainText = REPEATING_STREAM"
          >
            高重复线条样本
          </button>
        </div>
      </div>

      <!-- 中上部双列：原始明文 + 编码管线阶段 -->
      <div class="grid gap-3 xl:grid-cols-2">
        <div class="flex flex-col gap-1.5">
          <div class="flex items-center justify-between text-[12px]">
            <label for="filter-plain-input" class="font-semibold text-foreground">
              1. 原始 Content Stream 明文
            </label>
            <span v-if="pipelineResult" class="text-[11px] tabular-nums text-muted-foreground">
              原始 {{ pipelineResult.rawBytes }} B
            </span>
          </div>
          <textarea
            id="filter-plain-input"
            v-model="plainText"
            spellcheck="false"
            rows="5"
            class="w-full flex-1 resize-none rounded-md border border-input bg-background/70 p-2.5 font-mono text-[11px] leading-relaxed text-foreground focus-visible:outline-2 focus-visible:outline-ring"
          />
        </div>

        <div class="flex flex-col gap-2">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <span class="text-[12px] font-semibold text-foreground">
              2. 编码管线阶段（从上到下编码）
            </span>
            <span class="text-[11px] text-muted-foreground">支持串联</span>
          </div>

          <div
            v-if="activeFilters.length === 0"
            class="rounded-md border border-dashed border-input px-2.5 py-2.5 text-center text-[11px] text-muted-foreground"
          >
            当前未使用过滤器（以原始明文写入 stream）。可从下方点击添加。
          </div>

          <ol v-else class="divide-y divide-foreground/[0.06] rounded-md bg-background/60 px-2.5">
            <li
              v-for="(fName, idx) in activeFilters"
              :key="fName"
              class="flex items-center justify-between gap-2 py-1.5 text-[12px]"
            >
              <div class="min-w-0">
                <span class="mr-1.5 font-mono text-[11px] tabular-nums text-muted-foreground">
                  #{{ idx + 1 }}
                </span>
                <span class="font-mono font-semibold text-primary">/{{ fName }}</span>
              </div>
              <div class="flex shrink-0 items-center gap-0.5">
                <Button
                  type="button"
                  size="icon"
                  variant="ghost"
                  class="size-6"
                  :disabled="idx === 0"
                  aria-label="上移过滤器"
                  @click="moveFilter(idx, -1)"
                >
                  <ArrowUp class="size-3.5" />
                </Button>
                <Button
                  type="button"
                  size="icon"
                  variant="ghost"
                  class="size-6"
                  :disabled="idx === activeFilters.length - 1"
                  aria-label="下移过滤器"
                  @click="moveFilter(idx, 1)"
                >
                  <ArrowDown class="size-3.5" />
                </Button>
                <Button
                  type="button"
                  size="icon"
                  variant="ghost"
                  class="size-6 text-destructive"
                  aria-label="移除过滤器"
                  @click="removeFilter(idx)"
                >
                  <Trash2 class="size-3.5" />
                </Button>
              </div>
            </li>
          </ol>

          <div v-if="availableToAdd.length > 0" class="flex flex-wrap gap-1.5">
            <button
              v-for="item in availableToAdd"
              :key="item.id"
              type="button"
              class="inline-flex items-center gap-1 rounded-full border border-foreground/[0.12] bg-card px-2.5 py-0.5 text-[11px] text-foreground transition-all duration-150 hover:border-primary/40 hover:text-primary active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-ring motion-reduce:active:scale-100"
              @click="addFilter(item.id)"
            >
              <Plus class="size-3" aria-hidden="true" />
              {{ item.id }}
            </button>
          </div>
        </div>
      </div>

      <!-- 逐级体积变化与 Near-Black COS Stream 对象 -->
      <div v-if="pipelineResult" class="flex min-h-0 flex-1 flex-col gap-2.5">
        <div
          class="flex flex-wrap items-baseline justify-between gap-2 border-t border-foreground/[0.06] pt-2.5 text-[12px]"
        >
          <span>
            最终流长度：
            <strong class="font-mono font-semibold tabular-nums text-foreground">
              {{ pipelineResult.finalBytes }} B
            </strong>
            <span class="ml-1 text-[11px] text-muted-foreground">
              （原始 {{ pipelineResult.rawBytes }} B）
            </span>
          </span>
          <span
            class="text-[12px] font-semibold tabular-nums"
            :class="
              pipelineResult.totalRatioPercent <= 100
                ? 'text-emerald-700 dark:text-emerald-300'
                : 'text-amber-700 dark:text-amber-300'
            "
          >
            体积占比 {{ pipelineResult.totalRatioPercent }}%
          </span>
        </div>

        <div
          v-if="pipelineResult.unsupportedMessage"
          class="rounded-md border border-amber-500/30 bg-amber-50/80 px-2.5 py-1.5 text-[11px] text-amber-900 dark:bg-amber-500/10 dark:text-amber-200"
        >
          {{ pipelineResult.unsupportedMessage }}
        </div>

        <div
          v-if="pipelineResult.stages.length > 0"
          class="max-h-28 divide-y divide-foreground/[0.06] overflow-y-auto overscroll-contain rounded-md bg-background/60 px-3"
        >
          <div
            v-for="(stage, idx) in pipelineResult.stages"
            :key="stage.filter"
            class="space-y-1 py-2 text-[11px]"
          >
            <div class="flex flex-wrap items-center justify-between gap-2">
              <span class="font-semibold text-foreground">
                阶段 {{ idx + 1 }}：<code class="font-mono text-primary">/{{ stage.filter }}</code>
              </span>
              <span class="font-mono tabular-nums text-muted-foreground">
                {{ stage.inputBytes }} B → {{ stage.outputBytes }} B ({{ stage.ratioPercent }}%)
              </span>
            </div>
            <p class="text-muted-foreground">{{ stage.note }}</p>
            <div class="font-mono break-all text-apple-ink-80">HEX: {{ stage.hexPreview }}</div>
          </div>
        </div>

        <div
          class="flex min-h-0 flex-1 flex-col gap-1.5 rounded-lg bg-[#1d1d1f] p-3 text-[#f5f5f7] dark:bg-[#141416] dark:ring-1 dark:ring-white/[0.08]"
        >
          <div class="flex flex-wrap items-center justify-between gap-2 text-[11px]">
            <span class="font-semibold text-white">最终写入 PDF 的 COS Stream 对象</span>
            <span v-if="pipelineResult.decodeOrderFilters.length > 1" class="text-[#2997ff]">
              注意：/Filter 数组是解码顺序（编码顺序的逆序）
            </span>
          </div>
          <pre
            class="min-h-0 flex-1 overflow-auto overscroll-contain font-mono text-[11px] leading-relaxed text-[#d2d2d7]"
            >{{ pipelineResult.pdfStreamSnippet }}</pre>
        </div>
      </div>
    </section>

    <!-- 实验二：数字签章 /ByteRange 挖洞与篡改验证 -->
    <section
      class="flex min-h-0 flex-col gap-3 overflow-y-auto overscroll-contain rounded-lg border border-foreground/[0.08] bg-card p-4"
    >
      <div class="flex flex-wrap items-start justify-between gap-2">
        <div class="min-w-0 space-y-0.5">
          <h2 class="font-display text-[15px] font-semibold tracking-[-0.015em] text-foreground">
            实验二：数字签章
            <code class="font-mono text-primary">/ByteRange</code> 挖洞哈希与篡改检出
          </h2>
          <p class="text-[12px] leading-snug text-muted-foreground">
            签名字典本身的
            <code class="font-mono text-foreground">/Contents &lt;...&gt;</code>
            必须被排除在哈希计算外，否则无法自洽。
          </p>
        </div>

        <!-- 3 场景 Apple Segmented Control -->
        <div
          class="inline-flex flex-wrap items-center rounded-full bg-muted p-0.5"
          role="group"
          aria-label="ByteRange 验签演练场景"
        >
          <button
            type="button"
            class="rounded-full px-2.5 py-1 text-[11px] transition-all duration-150 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              signMode === 'valid'
                ? 'bg-card font-semibold text-foreground ring-1 ring-foreground/[0.06]'
                : 'text-muted-foreground hover:text-foreground'
            "
            :aria-pressed="signMode === 'valid'"
            @click="switchSignMode('valid')"
          >
            1. 正常已签章
          </button>
          <button
            type="button"
            class="rounded-full px-2.5 py-1 text-[11px] transition-all duration-150 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              signMode === 'tampered'
                ? 'bg-card font-semibold text-foreground ring-1 ring-foreground/[0.06]'
                : 'text-muted-foreground hover:text-foreground'
            "
            :aria-pressed="signMode === 'tampered'"
            @click="switchSignMode('tampered')"
          >
            2. 篡改 Range 1 正文
          </button>
          <button
            type="button"
            class="rounded-full px-2.5 py-1 text-[11px] transition-all duration-150 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              signMode === 'incremental'
                ? 'bg-card font-semibold text-foreground ring-1 ring-foreground/[0.06]'
                : 'text-muted-foreground hover:text-foreground'
            "
            :aria-pressed="signMode === 'incremental'"
            @click="switchSignMode('incremental')"
          >
            3. 末尾合法增量更新
          </button>
        </div>
      </div>

      <template v-if="byteRangeResult">
        <!-- 4 段字节带（体现挖洞镂空与增量延伸） -->
        <div
          class="space-y-1.5 rounded-md bg-[#f2f2f5] p-2.5 ring-1 ring-inset ring-black/[0.05] dark:bg-[#121214] dark:ring-white/[0.06]"
        >
          <div class="flex flex-wrap items-center justify-between gap-2 text-[11px]">
            <span class="font-mono font-semibold text-primary">
              /ByteRange [{{ byteRangeResult.byteRange.join(" ") }}]
            </span>
            <span class="tabular-nums text-muted-foreground">
              文件总长 {{ byteRangeResult.totalBytes }} B
            </span>
          </div>

          <div
            role="region"
            aria-label="签章字节范围"
            tabindex="0"
            class="byte-range-track flex min-h-11 w-full gap-1.5 overflow-x-auto text-[11px] font-semibold max-lg:overflow-x-auto max-lg:[&>div]:min-w-max"
          >
            <div
              class="flex min-w-max flex-col items-center justify-center rounded-l-[5px] px-2.5 py-1 transition-colors"
              :class="
                byteRangeResult.hashMatched
                  ? 'bg-[#2c2c2e] text-[#f5f5f7] ring-1 ring-inset ring-black/15 dark:bg-[#48484d] dark:text-white dark:ring-white/[0.18]'
                  : 'bg-destructive text-destructive-foreground'
              "
              :style="{
                flexGrow: byteRangeResult.range1Bytes,
                flexShrink: 0,
                flexBasis: 'auto',
              }"
            >
              <span class="whitespace-nowrap">Range 1 (已哈希)</span>
              <span class="whitespace-nowrap text-[10px] tabular-nums font-normal opacity-80"
                >{{ byteRangeResult.range1Bytes }} B</span
              >
            </div>
            <div
              class="sig-hole-stripe flex min-w-max flex-col items-center justify-center border border-dashed border-foreground/30 px-2.5 py-1 text-foreground"
              :style="{
                flexGrow: byteRangeResult.sigHoleBytes,
                flexShrink: 0,
                flexBasis: 'auto',
              }"
            >
              <span class="whitespace-nowrap">签名洞 /Contents</span>
              <span
                class="whitespace-nowrap text-[10px] tabular-nums font-normal text-muted-foreground"
                >{{ byteRangeResult.sigHoleBytes }} B (跳过)</span
              >
            </div>
            <div
              class="flex min-w-max flex-col items-center justify-center bg-[#2c2c2e] px-2.5 py-1 text-[#f5f5f7] ring-1 ring-inset ring-black/15 dark:bg-[#48484d] dark:text-white dark:ring-white/[0.18]"
              :class="byteRangeResult.appendedBytes > 0 ? '' : 'rounded-r-[5px]'"
              :style="{
                flexGrow: byteRangeResult.range2Bytes,
                flexShrink: 0,
                flexBasis: 'auto',
              }"
            >
              <span class="whitespace-nowrap">Range 2 (已哈希)</span>
              <span class="whitespace-nowrap text-[10px] tabular-nums font-normal opacity-80"
                >{{ byteRangeResult.range2Bytes }} B</span
              >
            </div>
            <div
              v-if="byteRangeResult.appendedBytes > 0"
              class="flex min-w-max flex-col items-center justify-center rounded-r-[5px] bg-[#0066cc]/[0.12] px-2.5 py-1 text-[#0055b3] ring-1 ring-inset ring-[#0066cc]/30 dark:bg-[#0a84ff]/[0.20] dark:text-[#7ab8ff] dark:ring-[#409cff]/35"
              :style="{
                flexGrow: byteRangeResult.appendedBytes,
                flexShrink: 0,
                flexBasis: 'auto',
              }"
            >
              <span class="whitespace-nowrap">Rev 2 增量</span>
              <span class="whitespace-nowrap text-[10px] tabular-nums font-normal opacity-85"
                >{{ byteRangeResult.appendedBytes }} B</span
              >
            </div>
          </div>
        </div>

        <div class="space-y-1">
          <label for="signed-clause-input" class="block text-[12px] font-semibold text-foreground">
            手动修改 Range 1 核心条款（实时重算 SHA-256）：
          </label>
          <div class="flex gap-2">
            <input
              id="signed-clause-input"
              v-model="signedClause"
              type="text"
              class="h-8 flex-1 rounded-sm border border-input bg-card px-2.5 font-mono text-[12px] text-foreground focus-visible:outline-2 focus-visible:outline-ring"
            />
            <Button
              type="button"
              size="xs"
              variant="outline"
              @click="signedClause = DEFAULT_SIGNED_CLAUSE"
            >
              恢复原值
            </Button>
          </div>
        </div>

        <div
          aria-live="polite"
          class="flex items-start gap-2 rounded-md border px-3 py-2"
          :class="
            !byteRangeResult.hashMatched
              ? 'border-destructive/35 bg-destructive/10 text-destructive'
              : !byteRangeResult.coversWholeFile
                ? 'border-amber-500/35 bg-amber-50/85 text-amber-900 dark:bg-amber-500/12 dark:text-amber-200'
                : 'border-emerald-600/30 bg-emerald-50/85 text-emerald-900 dark:bg-emerald-500/12 dark:text-emerald-200'
          "
        >
          <ShieldAlert v-if="!byteRangeResult.hashMatched" class="mt-0.5 size-4 shrink-0" />
          <FileWarning
            v-else-if="!byteRangeResult.coversWholeFile"
            class="mt-0.5 size-4 shrink-0"
          />
          <ShieldCheck v-else class="mt-0.5 size-4 shrink-0" />
          <div class="space-y-0.5 text-[12px]">
            <div class="font-semibold">{{ byteRangeResult.verdictTitle }}</div>
            <p class="leading-snug opacity-90">{{ byteRangeResult.verdictDetail }}</p>
          </div>
        </div>

        <div class="grid gap-1.5 rounded-md bg-background/60 px-3 py-2 font-mono text-[11px]">
          <div class="flex flex-wrap items-baseline justify-between gap-2">
            <span class="font-sans text-muted-foreground">基准 SHA-256 (CMS)</span>
            <span class="break-all text-foreground">{{ byteRangeResult.expectedHash }}</span>
          </div>
          <div
            class="flex flex-wrap items-baseline justify-between gap-2 border-t border-foreground/[0.06] pt-1.5"
          >
            <span class="inline-flex items-center gap-1.5 font-sans text-muted-foreground">
              <span>重算 SHA-256</span>
              <span
                class="inline-flex items-center gap-0.5 font-semibold"
                :class="
                  byteRangeResult.hashMatched
                    ? 'text-emerald-700 dark:text-emerald-300'
                    : 'text-destructive'
                "
              >
                <CheckCircle2 v-if="byteRangeResult.hashMatched" class="size-3" />
                {{ byteRangeResult.hashMatched ? "一致" : "不匹配" }}
              </span>
            </span>
            <span
              class="break-all"
              :class="
                byteRangeResult.hashMatched ? 'text-foreground' : 'font-semibold text-destructive'
              "
            >
              {{ byteRangeResult.actualHash }}
            </span>
          </div>
          <div
            class="flex flex-wrap items-center gap-4 border-t border-foreground/[0.06] pt-1.5 font-sans text-[11px] text-muted-foreground"
          >
            <span>
              字节哈希：<strong
                class="font-semibold"
                :class="
                  byteRangeResult.hashMatched
                    ? 'text-emerald-700 dark:text-emerald-300'
                    : 'text-destructive'
                "
                >{{ byteRangeResult.hashMatched ? "MATCHED" : "MISMATCH" }}</strong
              >
            </span>
            <span>
              全文件覆盖：<strong class="font-semibold text-foreground">{{
                byteRangeResult.coversWholeFile ? "是（至 EOF）" : "否（存在追加修订）"
              }}</strong>
            </span>
          </div>
        </div>

        <div
          class="flex min-h-0 flex-1 flex-col gap-1.5 rounded-lg bg-[#1d1d1f] p-3 text-[#f5f5f7] dark:bg-[#141416] dark:ring-1 dark:ring-white/[0.08]"
        >
          <div class="text-[11px] text-[#cccccc]">当前文件字节拼接示意图</div>
          <pre
            class="min-h-0 flex-1 overflow-auto overscroll-contain font-mono text-[11px] leading-relaxed"
          ><span class="text-[#d2d2d7]">{{ byteRangeResult.range1Text }}</span><span class="rounded-xs bg-white/15 px-1 text-[#ffd60a]">{{ byteRangeResult.sigHoleText }}</span><span class="text-[#d2d2d7]">{{ byteRangeResult.range2Text }}</span><span v-if="byteRangeResult.appendedText" class="text-[#2997ff]">{{ byteRangeResult.appendedText }}</span></pre>
        </div>
      </template>
    </section>
  </div>
</template>

<style scoped>
.sig-hole-stripe {
  background-image: repeating-linear-gradient(
    -45deg,
    rgb(128 128 135 / 8%) 0,
    rgb(128 128 135 / 8%) 6px,
    transparent 6px,
    transparent 12px
  );
}
</style>
