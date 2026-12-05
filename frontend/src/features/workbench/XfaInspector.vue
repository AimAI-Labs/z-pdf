<script setup lang="ts">
import { Check, Code2, Copy, Download, ListTree, RefreshCw, Search, X } from "@lucide/vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import type { PdfXfaResult } from "./api";

const MAX_LINE_RENDER_THRESHOLD = 3000;

const props = defineProps<{
  xfa?: PdfXfaResult;
  loading: boolean;
  error: string;
  filename: string;
}>();

const emit = defineEmits<{
  retry: [];
}>();

const mode = ref<"entries" | "xml">("entries");
const entryQuery = ref("");
const hideEmpty = ref(false);
const xmlSource = ref("data");
const xmlQuery = ref("");
const onlyMatchingLines = ref(false);
const copiedKey = ref<string | null>(null);
let copiedTimer: number | undefined;

watch(
  () => props.xfa,
  (next) => {
    entryQuery.value = "";
    xmlQuery.value = "";
    onlyMatchingLines.value = false;
    copiedKey.value = null;
    if (!next) return;
    mode.value = next.entries.length > 0 ? "entries" : "xml";
    if (next.dataXml) {
      xmlSource.value = "data";
    } else if (next.packets.length > 0) {
      xmlSource.value = "packet:0";
    } else {
      xmlSource.value = "data";
    }
  },
  { immediate: true },
);

onBeforeUnmount(() => {
  if (copiedTimer) {
    window.clearTimeout(copiedTimer);
    copiedTimer = undefined;
  }
});

const sourceOptions = computed(() => {
  const data = props.xfa;
  if (!data) return [];
  const options: {
    value: string;
    label: string;
    xml: string;
    truncated: boolean;
    fileSuffix: string;
  }[] = [];
  if (data.dataXml) {
    const rootLabel = data.dataRoot ? `<${data.dataRoot}>` : "<xfa:data>";
    options.push({
      value: "data",
      label: `业务数据 (${rootLabel})`,
      xml: data.dataXml,
      truncated: data.dataXmlTruncated,
      fileSuffix: "xfa-data",
    });
  }
  data.packets.forEach((packet, index) => {
    const safeSuffix = packet.name
      .toLowerCase()
      .replace(/[^a-z0-9_-]+/g, "-")
      .replace(/^-+|-+$/g, "");
    options.push({
      value: `packet:${index}`,
      label: `${packet.name} · ${formatBytes(packet.byteLength)}`,
      xml: packet.xml,
      truncated: packet.truncated,
      fileSuffix: `xfa-${safeSuffix || `packet-${index}`}`,
    });
  });
  return options;
});

const activeSource = computed(
  () =>
    sourceOptions.value.find((item) => item.value === xmlSource.value) ?? sourceOptions.value[0],
);

const filteredEntries = computed(() => {
  const list = props.xfa?.entries ?? [];
  const keyword = entryQuery.value.trim().toLowerCase();
  return list.filter((entry) => {
    if (hideEmpty.value && entry.value.trim() === "") return false;
    if (!keyword) return true;
    return (
      entry.path.toLowerCase().includes(keyword) ||
      entry.name.toLowerCase().includes(keyword) ||
      entry.value.toLowerCase().includes(keyword)
    );
  });
});

const xmlLines = computed(() => {
  const text = activeSource.value?.xml ?? "";
  return text ? text.split(/\r?\n/) : [];
});

const matchingLineCount = computed(() => {
  const keyword = xmlQuery.value.trim().toLowerCase();
  if (!keyword) return 0;
  let count = 0;
  for (const line of xmlLines.value) {
    if (line.toLowerCase().includes(keyword)) count += 1;
  }
  return count;
});

const displayedXmlLines = computed(() => {
  const keyword = xmlQuery.value.trim().toLowerCase();
  const lines = xmlLines.value;
  if (!onlyMatchingLines.value || !keyword) {
    return lines.map((text, index) => ({
      lineNumber: index + 1,
      text,
      matched: Boolean(keyword) && text.toLowerCase().includes(keyword),
    }));
  }
  const result: { lineNumber: number; text: string; matched: boolean }[] = [];
  for (let i = 0; i < lines.length; i += 1) {
    const text = lines[i] ?? "";
    if (text.toLowerCase().includes(keyword)) {
      result.push({ lineNumber: i + 1, text, matched: true });
    }
  }
  return result;
});

const usePlainCodeBlock = computed(
  () =>
    !onlyMatchingLines.value &&
    !xmlQuery.value.trim() &&
    xmlLines.value.length > MAX_LINE_RENDER_THRESHOLD,
);

function formatBytes(bytes: number) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MiB`;
}

function markCopied(key: string) {
  copiedKey.value = key;
  if (copiedTimer) window.clearTimeout(copiedTimer);
  copiedTimer = window.setTimeout(() => {
    copiedKey.value = null;
    copiedTimer = undefined;
  }, 1500);
}

async function copyValue(value: string, key: string, successMessage: string) {
  if (!navigator.clipboard?.writeText) {
    toast.error("当前浏览器环境不支持一键复制。");
    return;
  }
  try {
    await navigator.clipboard.writeText(value);
    markCopied(key);
    toast.success(successMessage);
  } catch {
    toast.error("复制失败，请手动选中复制。");
  }
}

function downloadXml() {
  const current = activeSource.value;
  if (!current || !current.xml) return;
  const base = props.filename.replace(/\.pdf$/i, "") || "document";
  const downloadName = `${base}-${current.fileSuffix}.xml`;
  const blob = new Blob([current.xml], { type: "application/xml;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const link = window.document.createElement("a");
  link.href = url;
  link.download = downloadName;
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}
</script>

<template>
  <div class="min-w-0 space-y-3">
    <InfoNotice tone="neutral">
      XFA 字段为只读。下方展示从 PDF 原始 XFA 流中提取的业务数据与分包 XML。
    </InfoNotice>

    <p
      v-if="loading"
      class="rounded-md border border-black/[0.08] bg-background px-3 py-6 text-center text-[12px] text-muted-foreground"
      role="status"
    >
      正在解析原始 XFA XML 数据…
    </p>

    <div v-else-if="error" class="space-y-2">
      <InfoNotice tone="danger" :description="error" />
      <Button type="button" variant="outline" size="xs" @click="emit('retry')">
        <RefreshCw class="size-3" />
        重试解析
      </Button>
    </div>

    <InfoNotice
      v-else-if="xfa && !xfa.present"
      tone="neutral"
      description="当前文档未包含可读取的 XFA 数据流。"
    />

    <template v-else-if="xfa">
      <div class="flex flex-wrap items-center gap-1.5">
        <Button
          type="button"
          size="xs"
          :variant="mode === 'entries' ? 'default' : 'outline'"
          @click="mode = 'entries'"
        >
          <ListTree class="size-3.5" />
          结构化数据 ({{ xfa.entries.length }})
        </Button>
        <Button
          type="button"
          size="xs"
          :variant="mode === 'xml' ? 'default' : 'outline'"
          @click="mode = 'xml'"
        >
          <Code2 class="size-3.5" />
          原始 XML ({{ sourceOptions.length }})
        </Button>
      </div>

      <template v-if="mode === 'entries'">
        <InfoNotice v-if="xfa.entriesTruncated" tone="warn">
          XFA 字段节点数量超过单文档展示上限，仅展示前
          {{ xfa.entries.length.toLocaleString() }} 条。
        </InfoNotice>

        <div class="space-y-2">
          <div class="relative flex items-center">
            <Search
              class="pointer-events-none absolute left-2.5 size-3.5 text-muted-foreground"
              aria-hidden="true"
            />
            <input
              v-model="entryQuery"
              type="text"
              placeholder="搜索字段路径或值…"
              aria-label="搜索 XFA 字段"
              class="h-8 w-full rounded-sm border border-input bg-background pr-7 pl-8 text-[12px] text-foreground transition-[border-color] duration-150 placeholder:text-muted-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring"
            />
            <button
              v-if="entryQuery"
              type="button"
              class="absolute right-1.5 inline-flex size-5 items-center justify-center rounded-sm text-muted-foreground hover:text-foreground"
              aria-label="清除搜索"
              @click="entryQuery = ''"
            >
              <X class="size-3" />
            </button>
          </div>

          <div
            class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-muted-foreground"
          >
            <label class="inline-flex cursor-pointer items-center gap-1.5 select-none">
              <input v-model="hideEmpty" type="checkbox" class="accent-primary" />
              隐藏空值
            </label>
            <span class="tabular-nums">
              显示 {{ filteredEntries.length }} / {{ xfa.entries.length }} 项
            </span>
          </div>
        </div>

        <InfoNotice
          v-if="xfa.entries.length === 0"
          tone="neutral"
          description="未从 datasets 中解析出结构化业务字段，可切换至「原始 XML」查看原始分包。"
        />

        <InfoNotice
          v-else-if="filteredEntries.length === 0"
          tone="neutral"
          description="没有匹配的 XFA 字段。"
        />

        <div
          v-else
          class="divide-y divide-black/[0.06] rounded-md border border-black/[0.08] bg-background"
        >
          <div
            v-for="(entry, index) in filteredEntries"
            :key="`${entry.path}-${index}`"
            class="group flex items-start justify-between gap-2 px-3 py-2.5"
          >
            <div class="min-w-0 flex-1 space-y-1">
              <p class="font-mono text-[11px] leading-snug break-all text-muted-foreground">
                {{ entry.path }}
              </p>
              <p class="text-[13px] leading-snug break-words text-foreground">
                {{ entry.value === "" ? "—" : entry.value }}
              </p>
            </div>
            <button
              type="button"
              class="mt-0.5 inline-flex size-6 shrink-0 items-center justify-center rounded-sm text-muted-foreground opacity-75 transition-colors hover:bg-card hover:text-foreground hover:opacity-100 focus-visible:opacity-100 focus-visible:outline-2 focus-visible:outline-ring"
              :aria-label="`复制 ${entry.path} 的值`"
              @click="copyValue(entry.value, `entry:${index}`, `已复制 ${entry.name} 的值`)"
            >
              <Check v-if="copiedKey === `entry:${index}`" class="size-3.5 text-emerald-600" />
              <Copy v-else class="size-3.5" />
            </button>
          </div>
        </div>
      </template>

      <template v-else>
        <div class="space-y-2">
          <div class="flex flex-wrap items-center gap-2">
            <Select v-model="xmlSource" :disabled="sourceOptions.length === 0">
              <SelectTrigger
                class="h-8 min-w-0 flex-1 bg-background text-[12px]"
                aria-label="选择 XFA XML 来源"
              >
                <SelectValue placeholder="选择 XML 分包" />
              </SelectTrigger>
              <SelectContent>
                <SelectItem
                  v-for="option in sourceOptions"
                  :key="option.value"
                  :value="option.value"
                  class="text-[12px]"
                >
                  {{ option.label }}
                </SelectItem>
              </SelectContent>
            </Select>

            <Button
              type="button"
              variant="outline"
              size="xs"
              :disabled="!activeSource?.xml"
              @click="
                activeSource &&
                copyValue(activeSource.xml, `xml:${activeSource.value}`, '已复制 XML 到剪贴板')
              "
            >
              <Check
                v-if="activeSource && copiedKey === `xml:${activeSource.value}`"
                class="size-3 text-emerald-600"
              />
              <Copy v-else class="size-3" />
              复制 XML
            </Button>

            <Button
              type="button"
              variant="outline"
              size="xs"
              :disabled="!activeSource?.xml"
              @click="downloadXml"
            >
              <Download class="size-3" />
              下载 .xml
            </Button>
          </div>

          <InfoNotice v-if="activeSource?.truncated" tone="warn">
            该 XML 内容超过展示长度上限，已截断尾部内容。
          </InfoNotice>

          <div class="relative flex items-center">
            <Search
              class="pointer-events-none absolute left-2.5 size-3.5 text-muted-foreground"
              aria-hidden="true"
            />
            <input
              v-model="xmlQuery"
              type="text"
              placeholder="搜索 XML 内容…"
              aria-label="搜索 XML 内容"
              class="h-8 w-full rounded-sm border border-input bg-background pr-7 pl-8 text-[12px] text-foreground transition-[border-color] duration-150 placeholder:text-muted-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring"
            />
            <button
              v-if="xmlQuery"
              type="button"
              class="absolute right-1.5 inline-flex size-5 items-center justify-center rounded-sm text-muted-foreground hover:text-foreground"
              aria-label="清除搜索"
              @click="xmlQuery = ''"
            >
              <X class="size-3" />
            </button>
          </div>

          <div
            class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-muted-foreground"
          >
            <label class="inline-flex cursor-pointer items-center gap-1.5 select-none">
              <input
                v-model="onlyMatchingLines"
                type="checkbox"
                class="accent-primary"
                :disabled="!xmlQuery.trim()"
              />
              仅显示匹配行
            </label>
            <span class="tabular-nums">
              <template v-if="xmlQuery.trim()">匹配 {{ matchingLineCount }} 行 · </template>
              共 {{ xmlLines.length }} 行
            </span>
          </div>
        </div>

        <InfoNotice v-if="!activeSource?.xml" tone="neutral" description="所选分包为空。" />

        <div
          v-else-if="usePlainCodeBlock"
          class="max-h-[32rem] overflow-auto rounded-md border border-black/[0.08] bg-background p-2.5"
        >
          <pre class="font-mono text-[11px] leading-[1.55] whitespace-pre text-foreground">{{
            activeSource.xml
          }}</pre>
        </div>

        <InfoNotice
          v-else-if="onlyMatchingLines && xmlQuery.trim() && displayedXmlLines.length === 0"
          tone="neutral"
          description="没有匹配的 XML 行。"
        />

        <div
          v-else
          class="max-h-[32rem] overflow-auto rounded-md border border-black/[0.08] bg-background py-1.5"
        >
          <div
            v-for="line in displayedXmlLines"
            :key="line.lineNumber"
            class="grid grid-cols-[3rem_minmax(0,1fr)] gap-2 px-2.5 py-0.5 font-mono text-[11px] leading-[1.5]"
            :class="line.matched ? 'bg-amber-100/70' : ''"
          >
            <span class="select-none text-right tabular-nums text-muted-foreground/70">
              {{ line.lineNumber }}
            </span>
            <span class="whitespace-pre text-foreground">{{ line.text }}</span>
          </div>
        </div>
      </template>
    </template>
  </div>
</template>
