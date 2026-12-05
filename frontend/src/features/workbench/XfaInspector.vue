<script setup lang="ts">
import {
  Check,
  Code2,
  Copy,
  Crosshair,
  Download,
  ListTree,
  RefreshCw,
  Search,
  WrapText,
  X,
} from "@lucide/vue";
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import CodePreview from "@/components/ui/CodePreview.vue";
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
import type { PdfXfaResult, XfaEntry } from "./api";

const ENTRIES_PER_PAGE = 75;
const MAX_FIELD_PREVIEW_LENGTH = 240;

const props = defineProps<{
  xfa?: PdfXfaResult;
  loading: boolean;
  error: string;
  filename: string;
  active: boolean;
  locatingPath?: string;
  locatedField?: { path: string; page: number };
}>();

const emit = defineEmits<{
  retry: [];
  locate: [XfaEntry];
}>();

const mode = ref<"entries" | "xml">("entries");
const entryQuery = ref("");
const hideEmpty = ref(false);
const entryPage = ref(1);
const xmlSource = ref("data");
const xmlQuery = ref("");
const onlyMatchingLines = ref(false);
const filteredXml = shallowRef<{ text: string; lineNumbers: number[] }>();
const filterError = ref(false);
const formattedXml = ref<string>();
const showFormatted = ref(false);
const formatting = ref(false);
let formatter: Worker | undefined;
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
  formatter?.terminate();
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
const displayedXml = computed(() =>
  showFormatted.value ? formattedXml.value : activeSource.value?.xml,
);

watch(activeSource, () => {
  formatter?.terminate();
  formatter = undefined;
  formattedXml.value = undefined;
  showFormatted.value = false;
  formatting.value = false;
});

function toggleXmlFormat() {
  if (formattedXml.value !== undefined) {
    showFormatted.value = !showFormatted.value;
    return;
  }
  const source = activeSource.value;
  if (!source?.xml || source.truncated || formatting.value) return;

  try {
    const worker = new Worker(new URL("./xmlFormat.worker.ts", import.meta.url), {
      type: "module",
    });
    formatter = worker;
    formatting.value = true;
    const finish = (text: string | null) => {
      worker.terminate();
      if (formatter !== worker) return;
      formatter = undefined;
      formatting.value = false;
      if (text === null) {
        toast.error("此分包无法格式化，仍可查看原始 XML。");
        return;
      }
      formattedXml.value = text;
      showFormatted.value = true;
    };
    worker.onmessage = (event: MessageEvent<{ text: string | null }>) => finish(event.data.text);
    worker.onerror = () => finish(null);
    worker.postMessage(source.xml);
  } catch {
    formatter?.terminate();
    formatter = undefined;
    formatting.value = false;
    toast.error("无法启动 XML 格式化。");
  }
}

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

watch([entryQuery, hideEmpty, () => props.xfa], () => {
  entryPage.value = 1;
});

const entryPageCount = computed(() =>
  Math.max(1, Math.ceil(filteredEntries.value.length / ENTRIES_PER_PAGE)),
);
const visibleEntries = computed(() => {
  const start = (entryPage.value - 1) * ENTRIES_PER_PAGE;
  return filteredEntries.value.slice(start, start + ENTRIES_PER_PAGE);
});

const xmlFilterActive = computed(() => onlyMatchingLines.value && Boolean(xmlQuery.value.trim()));
watch(
  () =>
    [
      props.active,
      mode.value,
      xmlFilterActive.value,
      displayedXml.value,
      xmlQuery.value.trim().toLowerCase(),
    ] as const,
  ([panelActive, viewMode, active, text, keyword], _, onCleanup) => {
    filteredXml.value = undefined;
    filterError.value = false;
    if (!panelActive || viewMode !== "xml" || !active || !text) return;
    let worker: Worker | undefined;
    const timer = window.setTimeout(() => {
      try {
        worker = new Worker(new URL("./xmlLineFilter.worker.ts", import.meta.url), {
          type: "module",
        });
      } catch {
        filterError.value = true;
        return;
      }
      worker.onmessage = (event: MessageEvent<{ text: string; lineNumbers: number[] }>) => {
        filteredXml.value = event.data;
        worker?.terminate();
      };
      worker.onerror = () => {
        filterError.value = true;
        worker?.terminate();
      };
      worker.postMessage({ text, keyword });
    }, 150);
    onCleanup(() => {
      window.clearTimeout(timer);
      worker?.terminate();
    });
  },
);

const xmlText = computed(() =>
  xmlFilterActive.value ? (filteredXml.value?.text ?? "") : (displayedXml.value ?? ""),
);

function copyXml() {
  if (activeSource.value) {
    void copyValue(
      activeSource.value.xml,
      `xml:${activeSource.value.value}`,
      "已复制 XML 到剪贴板",
    );
  }
}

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
      class="rounded-md border border-foreground/[0.08] bg-background px-3 py-6 text-center text-[12px] text-muted-foreground"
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

        <nav
          v-if="entryPageCount > 1"
          class="flex items-center justify-end gap-2 text-xs"
          aria-label="XFA 字段分页"
        >
          <Button
            type="button"
            variant="outline"
            size="xs"
            :disabled="entryPage === 1"
            @click="entryPage--"
          >
            上一页
          </Button>
          <span aria-live="polite">{{ entryPage }} / {{ entryPageCount }}</span>
          <Button
            type="button"
            variant="outline"
            size="xs"
            :disabled="entryPage === entryPageCount"
            @click="entryPage++"
          >
            下一页
          </Button>
        </nav>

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
          class="divide-y divide-foreground/[0.06] rounded-md border border-foreground/[0.08] bg-background"
        >
          <div
            v-for="entry in visibleEntries"
            :key="entry.path"
            class="group flex items-start justify-between gap-2 px-3 py-2.5"
            :class="{
              'bg-amber-50/80 ring-1 ring-inset ring-amber-500 dark:bg-amber-500/10 dark:ring-amber-400/60':
                locatedField?.path === entry.path,
            }"
          >
            <button
              type="button"
              class="min-w-0 flex-1 space-y-1 rounded-sm text-left outline-none focus-visible:ring-2 focus-visible:ring-ring"
              :aria-label="`定位 ${entry.path}`"
              :aria-busy="locatingPath === entry.path"
              @click="emit('locate', entry)"
            >
              <span
                class="block font-mono text-[11px] leading-snug break-all text-muted-foreground"
              >
                {{ entry.path }}
              </span>
              <span class="block text-[13px] leading-snug break-words text-foreground">
                {{ entry.value === "" ? "—" : entry.value.slice(0, MAX_FIELD_PREVIEW_LENGTH) }}
                <template v-if="entry.value.length > MAX_FIELD_PREVIEW_LENGTH">…</template>
              </span>
              <span
                class="flex items-center gap-1 text-[11px] text-muted-foreground group-hover:text-foreground"
              >
                <Crosshair class="size-3" />
                {{
                  locatingPath === entry.path
                    ? "定位中…"
                    : locatedField?.path === entry.path
                      ? `第 ${locatedField.page} 页`
                      : "定位"
                }}
              </span>
            </button>
            <CodePreview
              v-if="entry.value.length > MAX_FIELD_PREVIEW_LENGTH"
              :text="entry.value"
              :title="`字段 ${entry.name}`"
              language="plaintext"
              drawer-only
            >
              <Button
                type="button"
                size="xs"
                variant="outline"
                @click="copyValue(entry.value, entry.path, '已复制字段值')"
              >
                <Copy class="size-3" /> 复制完整值
              </Button>
            </CodePreview>
            <button
              type="button"
              class="mt-0.5 inline-flex size-6 shrink-0 items-center justify-center rounded-sm text-muted-foreground opacity-75 transition-colors hover:bg-card hover:text-foreground hover:opacity-100 focus-visible:opacity-100 focus-visible:outline-2 focus-visible:outline-ring"
              :aria-label="`复制 ${entry.path} 的值`"
              @click="copyValue(entry.value, entry.path, `已复制 ${entry.name} 的值`)"
            >
              <Check
                v-if="copiedKey === entry.path"
                class="size-3.5 text-emerald-600 dark:text-emerald-400"
              />
              <Copy v-else class="size-3.5" />
            </button>
          </div>
        </div>
      </template>

      <template v-else>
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
        </div>

        <InfoNotice v-if="activeSource?.truncated" tone="warn">
          该 XML 内容超过展示长度上限，已截断尾部内容。
        </InfoNotice>
        <div
          v-if="activeSource?.xml"
          class="flex flex-wrap items-center gap-2 text-[11px] text-muted-foreground"
        >
          <label class="inline-flex items-center gap-1.5">
            <input v-model="onlyMatchingLines" type="checkbox" class="accent-primary" />
            仅显示匹配行
          </label>
          <input
            v-if="onlyMatchingLines"
            v-model="xmlQuery"
            type="search"
            placeholder="筛选 XML 行…"
            aria-label="筛选 XML 行"
            class="h-7 min-w-0 flex-1 rounded-sm border border-input bg-background px-2"
          />
        </div>

        <div
          v-if="activeSource?.xml"
          class="flex h-[min(29rem,58vh)] min-h-60 flex-col gap-2 [&>button]:self-end"
        >
          <CodePreview
            v-if="active"
            :text="xmlText"
            :title="`原始 XML · ${activeSource.label}`"
            :line-numbers="xmlFilterActive ? filteredXml?.lineNumbers : undefined"
            language="xml"
          >
            <Button
              type="button"
              variant="ghost"
              size="xs"
              :disabled="formatting || activeSource.truncated"
              :aria-pressed="showFormatted"
              @click="toggleXmlFormat"
            >
              <WrapText class="size-3" />
              {{ formatting ? "格式化中…" : showFormatted ? "查看原文" : "格式化" }}
            </Button>
            <Button type="button" variant="ghost" size="xs" @click="copyXml">
              <Check
                v-if="copiedKey === `xml:${activeSource.value}`"
                class="size-3 text-emerald-600 dark:text-emerald-400"
              />
              <Copy v-else class="size-3" />
              复制原文
            </Button>
            <Button type="button" variant="ghost" size="xs" @click="downloadXml">
              <Download class="size-3" />
              下载 .xml
            </Button>
            <span v-if="xmlFilterActive" role="status" class="text-[11px] text-muted-foreground">
              {{
                filterError
                  ? "筛选失败"
                  : filteredXml
                    ? `匹配 ${filteredXml.lineNumbers.length} 行`
                    : "正在筛选…"
              }}
            </span>
          </CodePreview>
        </div>
        <InfoNotice v-else tone="neutral" description="所选分包为空。" />
      </template>
    </template>
  </div>
</template>
