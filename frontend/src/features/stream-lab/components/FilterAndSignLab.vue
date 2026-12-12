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
import StatusBadge from "@/components/ui/StatusBadge.vue";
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
  <div class="flex flex-col gap-5">
    <!-- 实验一：/Filter 过滤与编码管线 -->
    <section
      class="flex flex-col gap-4 rounded-lg border border-foreground/[0.08] bg-card p-4 sm:p-5"
    >
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div>
          <h2 class="text-[16px] font-semibold text-foreground">
            实验一：流过滤与编码管线（<code class="font-mono text-primary">/Filter</code> &amp;
            <code class="font-mono text-primary">/Length</code>）
          </h2>
          <p class="mt-0.5 text-[12px] text-muted-foreground">
            PDF 内容流在磁盘上并非总是明文：写入时按选定顺序编码，PDF 解析器读取时再按
            <code class="font-mono">/Filter</code> 数组<strong>逆序解码</strong>。
          </p>
        </div>
        <div class="flex flex-wrap items-center gap-1.5">
          <Button
            type="button"
            size="xs"
            variant="outline"
            @click="plainText = SAMPLE_PLAIN_STREAM"
          >
            标准绘图流样本
          </Button>
          <Button type="button" size="xs" variant="outline" @click="plainText = REPEATING_STREAM">
            高重复度线条样本（观察高压缩率）
          </Button>
        </div>
      </div>

      <div class="grid gap-4 lg:grid-cols-[minmax(300px,1fr)_minmax(340px,1.2fr)]">
        <!-- 左：输入流与过滤器队列 -->
        <div class="flex flex-col gap-3">
          <div class="space-y-1.5">
            <div class="flex items-center justify-between text-[12px]">
              <label for="filter-plain-input" class="font-semibold text-foreground">
                1. 原始未压缩 Content Stream 明文
              </label>
              <span v-if="pipelineResult" class="tabular-nums text-muted-foreground">
                原始 {{ pipelineResult.rawBytes }} B
              </span>
            </div>
            <textarea
              id="filter-plain-input"
              v-model="plainText"
              spellcheck="false"
              rows="7"
              class="w-full resize-y rounded-md border border-input bg-secondary/50 p-3 font-mono text-[12px] leading-relaxed text-foreground focus-visible:outline-2 focus-visible:outline-ring"
            />
          </div>

          <div class="space-y-2 rounded-md border border-foreground/[0.08] bg-background/60 p-3">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <span class="text-[12px] font-semibold text-foreground"
                >2. 编码管线阶段（从上到下依次编码）</span
              >
              <span class="text-[11px] text-muted-foreground"> 可串联多个过滤器 </span>
            </div>

            <div
              v-if="activeFilters.length === 0"
              class="rounded-sm border border-dashed border-input px-3 py-3 text-center text-[12px] text-muted-foreground"
            >
              当前未使用过滤器（以原始明文写入 stream）。可从下方点击添加。
            </div>

            <ol v-else class="space-y-1.5">
              <li
                v-for="(fName, idx) in activeFilters"
                :key="fName"
                class="flex items-center justify-between gap-2 rounded-sm border border-foreground/[0.08] bg-card px-2.5 py-1.5 text-[12px]"
              >
                <div class="min-w-0">
                  <span class="mr-1.5 font-mono text-[11px] text-muted-foreground"
                    >#{{ idx + 1 }}</span
                  >
                  <span class="font-mono font-semibold text-primary">/{{ fName }}</span>
                </div>
                <div class="flex shrink-0 items-center gap-1">
                  <Button
                    type="button"
                    size="icon"
                    variant="ghost"
                    class="size-6"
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
                    class="size-6"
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
                    class="size-6 text-destructive"
                    aria-label="移除过滤器"
                    @click="removeFilter(idx)"
                  >
                    <Trash2 />
                  </Button>
                </div>
              </li>
            </ol>

            <div v-if="availableToAdd.length > 0" class="flex flex-wrap gap-1.5 pt-1">
              <Button
                v-for="item in availableToAdd"
                :key="item.id"
                type="button"
                size="xs"
                variant="outline"
                @click="addFilter(item.id)"
              >
                <Plus class="size-3" />
                {{ item.id }}
              </Button>
            </div>
          </div>
        </div>

        <!-- 右：逐级体积变化与最终生成的 PDF Stream 对象 -->
        <div v-if="pipelineResult" class="flex flex-col gap-3">
          <div
            class="flex flex-wrap items-center justify-between gap-2 rounded-md border border-foreground/[0.08] bg-background/60 px-3 py-2 text-[12px]"
          >
            <span>
              最终流长度：<strong class="font-mono tabular-nums text-foreground"
                >{{ pipelineResult.finalBytes }} B</strong
              >
              （原始 {{ pipelineResult.rawBytes }} B）
            </span>
            <StatusBadge :tone="pipelineResult.totalRatioPercent <= 100 ? 'ok' : 'warn'">
              体积占比 {{ pipelineResult.totalRatioPercent }}%
            </StatusBadge>
          </div>

          <div
            v-if="pipelineResult.unsupportedMessage"
            class="rounded-md border border-amber-500/30 bg-amber-50/80 px-3 py-2 text-[12px] text-amber-900 dark:bg-amber-500/10 dark:text-amber-200"
          >
            {{ pipelineResult.unsupportedMessage }}
          </div>

          <!-- 逐级阶段明细 -->
          <div v-if="pipelineResult.stages.length > 0" class="space-y-2">
            <div
              v-for="(stage, idx) in pipelineResult.stages"
              :key="stage.filter"
              class="space-y-1.5 rounded-md border border-foreground/[0.08] bg-background/60 p-2.5 text-[12px]"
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
              <p class="text-[11px] text-muted-foreground">{{ stage.note }}</p>
              <div
                class="rounded-xs bg-secondary/70 px-2 py-1 font-mono text-[11px] break-all text-foreground/85"
              >
                HEX: {{ stage.hexPreview }}
              </div>
            </div>
          </div>

          <!-- 最终 PDF 对象语法输出 -->
          <div class="space-y-1.5 rounded-md border border-foreground/[0.08] bg-secondary/50 p-3">
            <div class="flex flex-wrap items-center justify-between gap-2 text-[12px]">
              <span class="font-semibold text-foreground">最终写入 PDF 的 COS Stream 对象</span>
              <span
                v-if="pipelineResult.decodeOrderFilters.length > 1"
                class="text-[11px] text-primary"
              >
                注意：/Filter 数组是解码顺序（编码顺序的逆序）！
              </span>
            </div>
            <pre class="overflow-x-auto font-mono text-[12px] leading-relaxed text-foreground">{{
              pipelineResult.pdfStreamSnippet
            }}</pre>
          </div>
        </div>
      </div>
    </section>

    <!-- 实验二：数字签章 /ByteRange 挖洞与篡改验证 -->
    <section
      class="flex flex-col gap-4 rounded-lg border border-foreground/[0.08] bg-card p-4 sm:p-5"
    >
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 class="text-[16px] font-semibold text-foreground">
            实验二：数字签章
            <code class="font-mono text-primary">/ByteRange</code> 挖洞哈希与篡改检出
          </h2>
          <p class="mt-0.5 text-[12px] text-muted-foreground">
            签名字典本身的
            <code class="font-mono">/Contents &lt;...&gt;</code>
            必须被排除在哈希计算外，否则“自己算自己的哈希”永远无法自洽。
          </p>
        </div>
        <div
          class="flex flex-wrap items-center gap-1.5"
          role="group"
          aria-label="ByteRange 验签演练场景"
        >
          <Button
            type="button"
            size="sm"
            :variant="signMode === 'valid' ? 'default' : 'outline'"
            @click="switchSignMode('valid')"
          >
            1. 正常已签章文档
          </Button>
          <Button
            type="button"
            size="sm"
            :variant="signMode === 'tampered' ? 'default' : 'outline'"
            @click="switchSignMode('tampered')"
          >
            2. 篡改 Range 1 正文
          </Button>
          <Button
            type="button"
            size="sm"
            :variant="signMode === 'incremental' ? 'default' : 'outline'"
            @click="switchSignMode('incremental')"
          >
            3. 末尾合法增量更新
          </Button>
        </div>
      </div>

      <template v-if="byteRangeResult">
        <!-- 4 段字节带直观图 -->
        <div class="space-y-2 rounded-md border border-foreground/[0.08] bg-background/60 p-3">
          <div class="flex flex-wrap items-center justify-between gap-2 text-[12px]">
            <span class="font-mono font-semibold text-primary">
              /ByteRange [{{ byteRangeResult.byteRange.join(" ") }}]
            </span>
            <span class="tabular-nums text-muted-foreground">
              文件总长 {{ byteRangeResult.totalBytes }} B
            </span>
          </div>

          <div
            class="flex min-h-11 w-full overflow-hidden rounded-md border border-foreground/[0.08] text-[11px] font-medium"
          >
            <div
              class="flex flex-col items-center justify-center bg-emerald-600/85 px-2 py-1 text-white"
              :style="{
                width: bytePercent(byteRangeResult.range1Bytes, byteRangeResult.totalBytes),
              }"
            >
              <span class="truncate">Range 1 (已哈希)</span>
              <span class="tabular-nums opacity-90">{{ byteRangeResult.range1Bytes }} B</span>
            </div>
            <div
              class="flex flex-col items-center justify-center bg-amber-500/85 px-2 py-1 text-white"
              :style="{
                width: bytePercent(byteRangeResult.sigHoleBytes, byteRangeResult.totalBytes),
              }"
            >
              <span class="truncate">签名洞 /Contents</span>
              <span class="tabular-nums opacity-90"
                >{{ byteRangeResult.sigHoleBytes }} B (跳过)</span
              >
            </div>
            <div
              class="flex flex-col items-center justify-center bg-emerald-600/85 px-2 py-1 text-white"
              :style="{
                width: bytePercent(byteRangeResult.range2Bytes, byteRangeResult.totalBytes),
              }"
            >
              <span class="truncate">Range 2 (已哈希)</span>
              <span class="tabular-nums opacity-90">{{ byteRangeResult.range2Bytes }} B</span>
            </div>
            <div
              v-if="byteRangeResult.appendedBytes > 0"
              class="flex flex-col items-center justify-center bg-sky-600/85 px-2 py-1 text-white"
              :style="{
                width: bytePercent(byteRangeResult.appendedBytes, byteRangeResult.totalBytes),
              }"
            >
              <span class="truncate">Rev 2 增量</span>
              <span class="tabular-nums opacity-90">{{ byteRangeResult.appendedBytes }} B</span>
            </div>
          </div>
        </div>

        <div class="grid gap-4 lg:grid-cols-2">
          <!-- 可亲手修改的 Range 1 关键字段 + 字节拼接预览 -->
          <div class="space-y-3 rounded-md border border-foreground/[0.08] bg-background/60 p-3">
            <div class="space-y-1">
              <label
                for="signed-clause-input"
                class="block text-[12px] font-semibold text-foreground"
              >
                试着手动修改 Range 1 中的核心条款字符串（实时重算 SHA-256）：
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

            <div class="space-y-1 text-[11px]">
              <div class="font-medium text-muted-foreground">当前文件片段示意图：</div>
              <pre
                class="max-h-44 overflow-auto rounded-sm bg-secondary/70 p-2.5 font-mono text-[11px] leading-relaxed text-foreground"
              ><span class="text-emerald-700 dark:text-emerald-300">{{ byteRangeResult.range1Text }}</span><span class="bg-amber-500/20 text-amber-900 dark:text-amber-200">{{ byteRangeResult.sigHoleText }}</span><span class="text-emerald-700 dark:text-emerald-300">{{ byteRangeResult.range2Text }}</span><span v-if="byteRangeResult.appendedText" class="text-sky-700 dark:text-sky-300">{{ byteRangeResult.appendedText }}</span></pre>
            </div>
          </div>

          <!-- 实时 SHA-256 哈希与结构复检结论 -->
          <div
            class="flex flex-col justify-between gap-3 rounded-md border border-foreground/[0.08] bg-background/60 p-3"
          >
            <div class="space-y-2.5">
              <div
                aria-live="polite"
                class="flex items-start gap-2.5 rounded-md border px-3 py-2.5"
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

              <div class="space-y-2 font-mono text-[11px]">
                <div class="rounded-sm border border-foreground/[0.08] bg-card p-2">
                  <div class="mb-0.5 font-sans text-[11px] text-muted-foreground">
                    签名时封存在 CMS 里的基准 SHA-256
                  </div>
                  <div class="break-all text-foreground">{{ byteRangeResult.expectedHash }}</div>
                </div>
                <div class="rounded-sm border border-foreground/[0.08] bg-card p-2">
                  <div
                    class="mb-0.5 flex items-center justify-between font-sans text-[11px] text-muted-foreground"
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

            <div class="flex flex-wrap gap-1.5 text-[11px] text-muted-foreground">
              <StatusBadge :tone="byteRangeResult.hashMatched ? 'ok' : 'warn'">
                字节哈希：{{ byteRangeResult.hashMatched ? "MATCHED" : "MISMATCH" }}
              </StatusBadge>
              <StatusBadge :tone="byteRangeResult.coversWholeFile ? 'ok' : 'warn'">
                全文件覆盖：{{
                  byteRangeResult.coversWholeFile ? "是 (至 EOF)" : "否 (存在追加修订)"
                }}
              </StatusBadge>
            </div>
          </div>
        </div>
      </template>
    </section>
  </div>
</template>
