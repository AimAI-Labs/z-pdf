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

function bytePercent(part: number, total: number): string {
  if (total <= 0) return "0%";
  return `${Math.max(6, Math.round((part / total) * 100))}%`;
}
</script>

<template>
  <div class="flex flex-col gap-6">
    <!-- 实验一：/Filter 过滤与编码管线 -->
    <section
      class="flex flex-col gap-5 rounded-lg border border-foreground/[0.08] bg-card p-5 sm:p-6"
    >
      <div class="flex flex-wrap items-start justify-between gap-3">
        <div class="space-y-1">
          <h2 class="font-display text-[20px] font-semibold tracking-[-0.018em] text-foreground">
            实验一：流过滤与编码管线（<code class="font-mono text-primary">/Filter</code> &amp;
            <code class="font-mono text-primary">/Length</code>）
          </h2>
          <p class="text-[14px] leading-[1.47] text-muted-foreground">
            PDF 内容流在磁盘上并非总是明文：写入时按选定顺序编码，PDF 解析器读取时再按
            <code class="font-mono text-foreground">/Filter</code> 数组<strong
              class="font-semibold text-foreground"
              >逆序解码</strong
            >。
          </p>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <button
            type="button"
            class="rounded-full border px-3 py-1 text-[12px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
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
            class="rounded-full border px-3 py-1 text-[12px] transition-all duration-150 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring motion-reduce:active:scale-100"
            :class="
              plainText === REPEATING_STREAM
                ? 'border-primary bg-primary/[0.06] font-semibold text-primary ring-1 ring-primary'
                : 'border-foreground/[0.12] bg-card text-foreground hover:border-foreground/25'
            "
            @click="plainText = REPEATING_STREAM"
          >
            高重复线条样本（看高压缩率）
          </button>
        </div>
      </div>

      <div class="grid gap-5 lg:grid-cols-[minmax(300px,1fr)_minmax(340px,1.2fr)]">
        <!-- 左：输入流与过滤器队列 -->
        <div class="flex flex-col gap-4">
          <div class="space-y-1.5">
            <div class="flex items-center justify-between text-[13px]">
              <label for="filter-plain-input" class="font-semibold text-foreground">
                1. 原始未压缩 Content Stream 明文
              </label>
              <span v-if="pipelineResult" class="text-[12px] tabular-nums text-muted-foreground">
                原始 {{ pipelineResult.rawBytes }} B
              </span>
            </div>
            <textarea
              id="filter-plain-input"
              v-model="plainText"
              spellcheck="false"
              rows="7"
              class="w-full resize-y rounded-md border border-input bg-background/70 p-3.5 font-mono text-[12px] leading-relaxed text-foreground focus-visible:outline-2 focus-visible:outline-ring"
            />
          </div>

          <div class="space-y-2.5 border-t border-foreground/[0.06] pt-4">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <span class="text-[13px] font-semibold text-foreground">
                2. 编码管线阶段（从上到下依次编码）
              </span>
              <span class="text-[11px] text-muted-foreground">支持多级串联</span>
            </div>

            <div
              v-if="activeFilters.length === 0"
              class="rounded-md border border-dashed border-input px-3 py-3 text-center text-[12px] text-muted-foreground"
            >
              当前未使用过滤器（以原始明文写入 stream）。可从下方点击添加。
            </div>

            <ol v-else class="divide-y divide-foreground/[0.06] rounded-md bg-background/60 px-3">
              <li
                v-for="(fName, idx) in activeFilters"
                :key="fName"
                class="flex items-center justify-between gap-2 py-2 text-[12px]"
              >
                <div class="min-w-0">
                  <span class="mr-2 font-mono text-[11px] tabular-nums text-muted-foreground">
                    #{{ idx + 1 }}
                  </span>
                  <span class="font-mono font-semibold text-primary">/{{ fName }}</span>
                </div>
                <div class="flex shrink-0 items-center gap-1">
                  <Button
                    type="button"
                    size="icon"
                    variant="ghost"
                    class="size-7"
                    :disabled="idx === 0"
                    aria-label="上移过滤器"
                    @click="moveFilter(idx, -1)"
                  >
                    <ArrowUp />
                  </Button>
                  <Button
                    type="button"
                    size="icon"
                    variant="ghost"
                    class="size-7"
                    :disabled="idx === activeFilters.length - 1"
                    aria-label="下移过滤器"
                    @click="moveFilter(idx, 1)"
                  >
                    <ArrowDown />
                  </Button>
                  <Button
                    type="button"
                    size="icon"
                    variant="ghost"
                    class="size-7 text-destructive"
                    aria-label="移除过滤器"
                    @click="removeFilter(idx)"
                  >
                    <Trash2 />
                  </Button>
                </div>
              </li>
            </ol>

            <div v-if="availableToAdd.length > 0" class="flex flex-wrap gap-1.5 pt-1">
              <button
                v-for="item in availableToAdd"
                :key="item.id"
                type="button"
                class="inline-flex items-center gap-1 rounded-full border border-foreground/[0.12] bg-card px-3 py-1 text-[12px] text-foreground transition-all duration-150 hover:border-primary/40 hover:text-primary active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-ring motion-reduce:active:scale-100"
                @click="addFilter(item.id)"
              >
                <Plus class="size-3" aria-hidden="true" />
                {{ item.id }}
              </button>
            </div>
          </div>
        </div>

        <!-- 右：逐级体积变化与 Near-Black COS Stream 对象 -->
        <div v-if="pipelineResult" class="flex flex-col gap-4">
          <div class="flex flex-wrap items-baseline justify-between gap-2 text-[13px]">
            <span>
              最终流长度：
              <strong class="font-mono font-semibold tabular-nums text-foreground">
                {{ pipelineResult.finalBytes }} B
              </strong>
              <span class="ml-1 text-[12px] text-muted-foreground">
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
            class="rounded-md border border-amber-500/30 bg-amber-50/80 px-3 py-2 text-[12px] text-amber-900 dark:bg-amber-500/10 dark:text-amber-200"
          >
            {{ pipelineResult.unsupportedMessage }}
          </div>

          <!-- 逐级阶段流（去掉边框套娃） -->
          <div
            v-if="pipelineResult.stages.length > 0"
            class="divide-y divide-foreground/[0.06] rounded-md bg-background/60 px-3.5"
          >
            <div
              v-for="(stage, idx) in pipelineResult.stages"
              :key="stage.filter"
              class="space-y-1.5 py-3 text-[12px]"
            >
              <div class="flex flex-wrap items-center justify-between gap-2">
                <span class="font-semibold text-foreground">
                  阶段 {{ idx + 1 }}：<code class="font-mono text-primary"
                    >/{{ stage.filter }}</code
                  >
                </span>
                <span class="font-mono text-[11px] tabular-nums text-muted-foreground">
                  {{ stage.inputBytes }} B → {{ stage.outputBytes }} B ({{ stage.ratioPercent }}%)
                </span>
              </div>
              <p class="text-[12px] text-muted-foreground">{{ stage.note }}</p>
              <div class="font-mono text-[11px] break-all text-apple-ink-80">
                HEX: {{ stage.hexPreview }}
              </div>
            </div>
          </div>

          <!-- 最终 PDF 对象语法输出（Near-Black Code Tile） -->
          <div
            class="space-y-2 rounded-lg bg-[#1d1d1f] p-4 text-[#f5f5f7] dark:bg-[#141416] dark:ring-1 dark:ring-white/[0.08]"
          >
            <div class="flex flex-wrap items-center justify-between gap-2 text-[12px]">
              <span class="font-semibold text-white">最终写入 PDF 的 COS Stream 对象</span>
              <span
                v-if="pipelineResult.decodeOrderFilters.length > 1"
                class="text-[11px] text-[#2997ff]"
              >
                注意：/Filter 数组是解码顺序（编码顺序的逆序）
              </span>
            </div>
            <pre class="overflow-x-auto font-mono text-[12px] leading-relaxed text-[#d2d2d7]">{{
              pipelineResult.pdfStreamSnippet
            }}</pre>
          </div>
        </div>
      </div>
    </section>

    <!-- 实验二：数字签章 /ByteRange 挖洞与篡改验证 -->
    <section
      class="flex flex-col gap-5 rounded-lg border border-foreground/[0.08] bg-card p-5 sm:p-6"
    >
      <div class="flex flex-wrap items-start justify-between gap-3">
        <div class="space-y-1">
          <h2 class="font-display text-[20px] font-semibold tracking-[-0.018em] text-foreground">
            实验二：数字签章
            <code class="font-mono text-primary">/ByteRange</code> 挖洞哈希与篡改检出
          </h2>
          <p class="text-[14px] leading-[1.47] text-muted-foreground">
            签名字典本身的
            <code class="font-mono text-foreground">/Contents &lt;...&gt;</code>
            必须被排除在哈希计算外，否则“自己算自己的哈希”永远无法自洽。
          </p>
        </div>

        <!-- 3 场景 Apple Segmented Control -->
        <div
          class="inline-flex flex-wrap items-center rounded-full bg-muted p-1"
          role="group"
          aria-label="ByteRange 验签演练场景"
        >
          <button
            type="button"
            class="rounded-full px-3 py-1 text-[12px] transition-all duration-150 focus-visible:outline-2 focus-visible:outline-ring"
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
            class="rounded-full px-3 py-1 text-[12px] transition-all duration-150 focus-visible:outline-2 focus-visible:outline-ring"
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
            class="rounded-full px-3 py-1 text-[12px] transition-all duration-150 focus-visible:outline-2 focus-visible:outline-ring"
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
        <div class="space-y-2.5 rounded-md bg-background/60 p-4">
          <div class="flex flex-wrap items-center justify-between gap-2 text-[12px]">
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
            class="flex min-h-12 w-full gap-1 overflow-hidden rounded-md p-0.5 text-[11px] font-semibold max-lg:overflow-x-auto max-lg:[&>div]:min-w-max"
          >
            <div
              class="flex flex-col items-center justify-center rounded-l-[5px] px-2 py-1 transition-colors"
              :class="
                byteRangeResult.hashMatched
                  ? 'bg-[#1d1d1f] text-white dark:bg-[#e5e5ea] dark:text-[#1d1d1f]'
                  : 'bg-destructive text-destructive-foreground'
              "
              :style="{
                width: bytePercent(byteRangeResult.range1Bytes, byteRangeResult.totalBytes),
              }"
            >
              <span class="truncate">Range 1 (已哈希)</span>
              <span class="tabular-nums font-normal opacity-80"
                >{{ byteRangeResult.range1Bytes }} B</span
              >
            </div>
            <div
              class="sig-hole-stripe flex flex-col items-center justify-center border border-dashed border-foreground/30 px-2 py-1 text-foreground"
              :style="{
                width: bytePercent(byteRangeResult.sigHoleBytes, byteRangeResult.totalBytes),
              }"
            >
              <span class="truncate">签名洞 /Contents</span>
              <span class="tabular-nums font-normal text-muted-foreground"
                >{{ byteRangeResult.sigHoleBytes }} B (跳过)</span
              >
            </div>
            <div
              class="flex flex-col items-center justify-center bg-[#1d1d1f] px-2 py-1 text-white dark:bg-[#e5e5ea] dark:text-[#1d1d1f]"
              :class="byteRangeResult.appendedBytes > 0 ? '' : 'rounded-r-[5px]'"
              :style="{
                width: bytePercent(byteRangeResult.range2Bytes, byteRangeResult.totalBytes),
              }"
            >
              <span class="truncate">Range 2 (已哈希)</span>
              <span class="tabular-nums font-normal opacity-80"
                >{{ byteRangeResult.range2Bytes }} B</span
              >
            </div>
            <div
              v-if="byteRangeResult.appendedBytes > 0"
              class="flex flex-col items-center justify-center rounded-r-[5px] border-t-2 border-t-primary bg-primary/[0.12] px-2 py-1 text-primary dark:bg-primary/[0.2] dark:text-[#409cff]"
              :style="{
                width: bytePercent(byteRangeResult.appendedBytes, byteRangeResult.totalBytes),
              }"
            >
              <span class="truncate">Rev 2 增量</span>
              <span class="tabular-nums font-normal opacity-85"
                >{{ byteRangeResult.appendedBytes }} B</span
              >
            </div>
          </div>
        </div>

        <div class="grid gap-5 lg:grid-cols-2">
          <!-- 左：可修改文本 + Near-Black 字节示意图 -->
          <div class="flex flex-col gap-3">
            <div class="space-y-1.5">
              <label
                for="signed-clause-input"
                class="block text-[12px] font-semibold text-foreground"
              >
                手动修改 Range 1 核心条款（实时重算 SHA-256）：
              </label>
              <div class="flex gap-2">
                <input
                  id="signed-clause-input"
                  v-model="signedClause"
                  type="text"
                  class="h-9 flex-1 rounded-sm border border-input bg-card px-3 font-mono text-[12px] text-foreground focus-visible:outline-2 focus-visible:outline-ring"
                />
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  @click="signedClause = DEFAULT_SIGNED_CLAUSE"
                >
                  恢复原值
                </Button>
              </div>
            </div>

            <div
              class="flex-1 space-y-1.5 rounded-lg bg-[#1d1d1f] p-4 text-[#f5f5f7] dark:bg-[#141416] dark:ring-1 dark:ring-white/[0.08]"
            >
              <div class="text-[11px] text-[#cccccc]">当前文件字节拼接示意图</div>
              <pre
                class="max-h-48 overflow-auto font-mono text-[11px] leading-relaxed"
              ><span class="text-[#d2d2d7]">{{ byteRangeResult.range1Text }}</span><span class="rounded-xs bg-white/15 px-1 text-[#ffd60a]">{{ byteRangeResult.sigHoleText }}</span><span class="text-[#d2d2d7]">{{ byteRangeResult.range2Text }}</span><span v-if="byteRangeResult.appendedText" class="text-[#2997ff]">{{ byteRangeResult.appendedText }}</span></pre>
            </div>
          </div>

          <!-- 右：SHA-256 哈希对比与结论 -->
          <div class="flex flex-col justify-between gap-4 rounded-md bg-background/60 p-4 sm:p-5">
            <div class="space-y-3.5">
              <div
                aria-live="polite"
                class="flex items-start gap-2.5 rounded-md border px-3.5 py-3"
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
                  <p class="leading-relaxed opacity-90">{{ byteRangeResult.verdictDetail }}</p>
                </div>
              </div>

              <div class="divide-y divide-foreground/[0.06] font-mono text-[11px]">
                <div class="py-2.5">
                  <div class="mb-1 font-sans text-[11px] text-muted-foreground">
                    签名时封存在 CMS 里的基准 SHA-256
                  </div>
                  <div class="break-all text-foreground">{{ byteRangeResult.expectedHash }}</div>
                </div>
                <div class="py-2.5">
                  <div
                    class="mb-1 flex items-center justify-between font-sans text-[11px] text-muted-foreground"
                  >
                    <span>验签时重算 SHA-256 (Range 1 + Range 2)</span>
                    <span
                      class="inline-flex items-center gap-1 font-semibold"
                      :class="
                        byteRangeResult.hashMatched
                          ? 'text-emerald-700 dark:text-emerald-300'
                          : 'text-destructive'
                      "
                    >
                      <CheckCircle2 v-if="byteRangeResult.hashMatched" class="size-3" />
                      {{ byteRangeResult.hashMatched ? "一致" : "不匹配" }}
                    </span>
                  </div>
                  <div
                    class="break-all"
                    :class="
                      byteRangeResult.hashMatched
                        ? 'text-foreground'
                        : 'font-semibold text-destructive'
                    "
                  >
                    {{ byteRangeResult.actualHash }}
                  </div>
                </div>
              </div>
            </div>

            <div
              class="flex flex-wrap items-center gap-4 border-t border-foreground/[0.06] pt-3 text-[12px] text-muted-foreground"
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
