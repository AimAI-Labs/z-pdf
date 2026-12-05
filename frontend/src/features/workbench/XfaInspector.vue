<script setup lang="ts">
import {
  Check,
  ChevronDown,
  ChevronRight,
  ChevronsDownUp,
  ChevronsUpDown,
  Code2,
  Copy,
  Crosshair,
  Download,
  Folder,
  FolderOpen,
  ListTree,
  RefreshCw,
  RotateCcw,
  Save,
  Search,
  SlidersHorizontal,
  Undo2,
  WrapText,
  X,
} from "@lucide/vue";
import { TreeItem, TreeRoot } from "reka-ui";
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, useTemplateRef, watch } from "vue";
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
import type {
  PdfXfaResult,
  XfaBindMatch,
  XfaBindingChange,
  XfaEntry,
  XfaTemplateField,
} from "./api";
import { buildTemplateTree, type EffectiveTemplateField } from "./xfaTemplateTree";

const ENTRIES_PER_PAGE = 75;
const MAX_FIELD_PREVIEW_LENGTH = 240;

type BindFilter = "ALL" | XfaBindMatch | "MODIFIED";

const uiKindLabels: Record<string, string> = {
  textEdit: "文本",
  numericEdit: "数值",
  dateTimeEdit: "日期时间",
  checkButton: "复选框",
  choiceList: "下拉列表",
  exclGroup: "单选组",
  signature: "签名域",
  button: "按钮",
  imageEdit: "图像",
  barcode: "条码",
  unknown: "未知控件",
};

const bindMatchLabels: Record<XfaBindMatch, string> = {
  once: "按名称 (once)",
  dataRef: "数据引用 (dataRef)",
  global: "全局 (global)",
  none: "无绑定 (none)",
};

const bindMatchBadgeLabels: Record<XfaBindMatch, string> = {
  once: "按名称",
  dataRef: "数据引用",
  global: "全局",
  none: "无绑定",
};

const props = defineProps<{
  xfa?: PdfXfaResult;
  loading: boolean;
  error: string;
  filename: string;
  active: boolean;
  dynamicXfa?: boolean;
  canEditTemplate?: boolean;
  editDisabledReason?: string;
  busy?: boolean;
  bindingDraft: ReadonlyMap<string, XfaBindingChange>;
  selectedTemplateNodePath?: string | null;
  locatingPath?: string;
  locatedField?: { path: string; page: number };
}>();

const emit = defineEmits<{
  retry: [];
  locate: [XfaEntry];
  "locate-template": [XfaTemplateField];
  "select-template": [nodePath: string | null];
  "update-binding": [nodePath: string, change: XfaBindingChange | undefined];
  "reset-bindings": [];
  "apply-bindings": [exportAfter: boolean];
}>();

const bindingListEl = useTemplateRef<HTMLDivElement>("bindingListEl");

const mode = ref<"bindings" | "entries" | "xml">("entries");
const bindQuery = ref("");
const bindFilter = ref<BindFilter>("ALL");
const expandedGroupIds = ref<string[]>([]);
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

const templateFields = computed(() => props.xfa?.templateFields ?? []);
const hasTemplateFields = computed(() => templateFields.value.length > 0);

watch(
  () => props.xfa,
  (next) => {
    bindQuery.value = "";
    bindFilter.value = "ALL";
    entryQuery.value = "";
    xmlQuery.value = "";
    onlyMatchingLines.value = false;
    copiedKey.value = null;
    if (!next) return;
    const templateCount = next.templateFields?.length ?? 0;
    if (props.dynamicXfa && templateCount > 0) {
      mode.value = "bindings";
    } else if (next.entries.length > 0) {
      mode.value = "entries";
    } else if (templateCount > 0) {
      mode.value = "bindings";
    } else {
      mode.value = "xml";
    }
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

function toEffective(field: XfaTemplateField): EffectiveTemplateField {
  const draft = props.bindingDraft.get(field.nodePath);
  if (!draft) {
    return {
      original: field,
      modified: false,
      name: field.name,
      bindMatch: field.bindMatch,
      bindRef: field.bindRef ?? "",
      dataPattern: field.dataPattern ?? "",
      defaultValue: field.defaultValue ?? "",
    };
  }
  return {
    original: field,
    modified: true,
    name: draft.name,
    bindMatch: draft.bindMatch,
    bindRef: draft.bindRef ?? "",
    dataPattern: draft.dataPattern ?? "",
    defaultValue: draft.updateDefaultValue
      ? (draft.defaultValue ?? "")
      : (field.defaultValue ?? ""),
  };
}

const effectiveFields = computed(() => templateFields.value.map(toEffective));

const filteredTemplateFields = computed(() => {
  const keyword = bindQuery.value.trim().toLowerCase();
  return effectiveFields.value.filter((item) => {
    const { original } = item;
    if (bindFilter.value === "MODIFIED" && !item.modified) return false;
    if (
      bindFilter.value !== "ALL" &&
      bindFilter.value !== "MODIFIED" &&
      item.bindMatch !== bindFilter.value
    ) {
      return false;
    }
    if (!keyword) return true;
    return (
      original.caption.toLowerCase().includes(keyword) ||
      item.name.toLowerCase().includes(keyword) ||
      original.name.toLowerCase().includes(keyword) ||
      original.somPath.toLowerCase().includes(keyword) ||
      item.bindRef.toLowerCase().includes(keyword)
    );
  });
});

const templateTree = computed(() => buildTemplateTree(filteredTemplateFields.value));
const isFilteringBindings = computed(
  () => Boolean(bindQuery.value.trim()) || bindFilter.value !== "ALL",
);
const effectiveExpandedKeys = computed(() =>
  isFilteringBindings.value ? templateTree.value.allGroupIds : expandedGroupIds.value,
);
const selectedTemplateItem = computed(() =>
  props.selectedTemplateNodePath
    ? effectiveFields.value.find(
        (item) => item.original.nodePath === props.selectedTemplateNodePath,
      )
    : undefined,
);

watch(
  () => props.xfa,
  () => {
    expandedGroupIds.value = buildTemplateTree(effectiveFields.value).defaultExpandedIds;
  },
  { immediate: true },
);

function handleExpandedUpdate(keys: string[]) {
  if (!isFilteringBindings.value) {
    expandedGroupIds.value = keys;
  }
}

function expandAllGroups() {
  expandedGroupIds.value = [...templateTree.value.allGroupIds];
}

function collapseAllGroups() {
  expandedGroupIds.value = [];
}

watch(
  () => props.selectedTemplateNodePath,
  async (nodePath) => {
    if (!nodePath) return;
    if (mode.value !== "bindings") {
      mode.value = "bindings";
    }
    const visible = filteredTemplateFields.value.some(
      (item) => item.original.nodePath === nodePath,
    );
    if (!visible) {
      bindQuery.value = "";
      bindFilter.value = "ALL";
      await nextTick();
    }
    const ancestors = templateTree.value.ancestorMap.get(nodePath) ?? [];
    if (ancestors.length > 0) {
      const merged = new Set(expandedGroupIds.value);
      for (const id of ancestors) merged.add(id);
      expandedGroupIds.value = [...merged];
    }
    await nextTick();
    const targetEl = bindingListEl.value?.querySelector<HTMLElement>(
      `[data-template-node="${CSS.escape(nodePath)}"]`,
    );
    targetEl?.scrollIntoView({ block: "nearest", inline: "nearest" });
  },
);

const uniqueDataRefSuggestions = computed(() => {
  const entries = props.xfa?.entries ?? [];
  const seen = new Set<string>();
  const suggestions: { ref: string; path: string; preview: string }[] = [];
  for (const entry of entries) {
    const normalized = entry.path.replace(/\[\d+\]/g, "[*]");
    const refExpr = `$.${normalized}`;
    if (seen.has(refExpr)) continue;
    seen.add(refExpr);
    const val = entry.value.trim();
    suggestions.push({
      ref: refExpr,
      path: entry.path,
      preview: val.length > 24 ? `${val.slice(0, 24)}…` : val,
    });
    if (suggestions.length >= 200) break;
  }
  return suggestions;
});

function validateFieldName(name: string): string | null {
  if (!name) return null;
  if (name.length > 256) return "名称长度不能超过 256 字符。";
  if (/[.[\]\s]/.test(name)) return "字段名不能包含句点 (.)、方括号 ([]) 或空白字符。";
  return null;
}

function commitTemplateFieldEdit(
  item: EffectiveTemplateField,
  patch: Partial<{
    name: string;
    bindMatch: XfaBindMatch;
    bindRef: string;
    dataPattern: string;
    defaultValue: string;
  }>,
) {
  const original = item.original;
  const nextName = patch.name ?? item.name;
  const nextBindMatch = patch.bindMatch ?? item.bindMatch;
  const nextBindRef = nextBindMatch === "dataRef" ? (patch.bindRef ?? item.bindRef) : "";
  const nextDataPattern = nextBindMatch === "none" ? "" : (patch.dataPattern ?? item.dataPattern);
  const nextDefaultValue = patch.defaultValue ?? item.defaultValue;

  const origBindRef = original.bindRef ?? "";
  const origPattern = original.dataPattern ?? "";
  const origDefault = original.defaultValue ?? "";

  const defaultValueChanged = original.editableValue && nextDefaultValue !== origDefault;
  const sameAsOriginal =
    nextName === original.name &&
    nextBindMatch === original.bindMatch &&
    (nextBindMatch !== "dataRef" || nextBindRef.trim() === origBindRef) &&
    nextDataPattern.trim() === origPattern &&
    !defaultValueChanged;

  if (sameAsOriginal) {
    emit("update-binding", original.nodePath, undefined);
    return;
  }

  const change: XfaBindingChange = {
    nodePath: original.nodePath,
    expectedName: original.name,
    name: nextName,
    bindMatch: nextBindMatch,
    bindRef: nextBindMatch === "dataRef" ? nextBindRef : null,
    dataPattern:
      nextBindMatch === "none"
        ? null
        : nextDataPattern.trim() !== ""
          ? nextDataPattern.trim()
          : origPattern !== ""
            ? ""
            : null,
    updateDefaultValue: defaultValueChanged,
    defaultValue: defaultValueChanged ? nextDefaultValue : null,
  };
  emit("update-binding", original.nodePath, change);
}

function selectTemplateTreeField(field: EffectiveTemplateField) {
  emit("select-template", field.original.nodePath);
  emit("locate-template", field.original);
}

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
      {{
        dynamicXfa
          ? "支持像 LiveCycle Designer ES2 一样查看和编辑模板字段绑定与默认值，并导出为新的 PDF 模板。"
          : "XFA 数据流字段为只读，可查看模板字段绑定关系、结构化业务数据与原始分包 XML。"
      }}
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
          v-if="hasTemplateFields || xfa.templateEditable"
          type="button"
          size="xs"
          :variant="mode === 'bindings' ? 'default' : 'outline'"
          @click="mode = 'bindings'"
        >
          <SlidersHorizontal class="size-3.5" />
          模板绑定 ({{ templateFields.length }})
        </Button>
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

      <template v-if="mode === 'bindings'">
        <InfoNotice v-if="!canEditTemplate && editDisabledReason" tone="neutral">
          {{ editDisabledReason }}
        </InfoNotice>

        <InfoNotice v-if="xfa.templateFieldsTruncated" tone="warn">
          模板字段数量超过单文档展示上限，仅展示前
          {{ templateFields.length.toLocaleString() }} 项。
        </InfoNotice>

        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex flex-wrap items-center gap-1.5">
            <span
              v-if="bindingDraft.size > 0"
              class="inline-flex items-center rounded-full border border-amber-600/25 bg-amber-50/90 px-2.5 py-0.5 text-[11px] font-medium text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-200"
              role="status"
            >
              已修改 {{ bindingDraft.size }} 项
            </span>
            <Button
              v-if="bindingDraft.size > 0"
              type="button"
              variant="ghost"
              size="xs"
              :disabled="busy"
              @click="emit('reset-bindings')"
            >
              <RotateCcw class="size-3" />
              撤销全部
            </Button>
          </div>

          <div class="ml-auto flex flex-wrap items-center gap-1.5">
            <Button
              type="button"
              variant="outline"
              size="xs"
              :disabled="!canEditTemplate || bindingDraft.size === 0 || busy"
              @click="emit('apply-bindings', false)"
            >
              <Save class="size-3" />
              应用修改
            </Button>
            <Button
              type="button"
              variant="default"
              size="xs"
              :disabled="
                !xfa.templateEditable || busy || (bindingDraft.size > 0 && !canEditTemplate)
              "
              @click="emit('apply-bindings', true)"
            >
              <Download class="size-3" />
              导出新 PDF 模板
            </Button>
          </div>
        </div>

        <div class="space-y-2">
          <div class="relative flex items-center">
            <Search
              class="pointer-events-none absolute left-2.5 size-3.5 text-muted-foreground"
              aria-hidden="true"
            />
            <input
              v-model="bindQuery"
              type="text"
              placeholder="搜索标题、字段名、路径或绑定引用…"
              aria-label="搜索模板字段"
              class="h-8 w-full rounded-sm border border-input bg-background pr-7 pl-8 text-[12px] text-foreground transition-[border-color] duration-150 placeholder:text-muted-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring"
            />
            <button
              v-if="bindQuery"
              type="button"
              class="absolute right-1.5 inline-flex size-5 items-center justify-center rounded-sm text-muted-foreground hover:text-foreground"
              aria-label="清除搜索"
              @click="bindQuery = ''"
            >
              <X class="size-3" />
            </button>
          </div>

          <div class="flex flex-wrap items-center justify-between gap-1.5">
            <div class="flex flex-wrap items-center gap-1" role="group" aria-label="绑定方式筛选">
              <Button
                v-for="opt in [
                  { value: 'ALL', label: '全部' },
                  { value: 'dataRef', label: '数据引用' },
                  { value: 'once', label: '按名称' },
                  { value: 'global', label: '全局' },
                  { value: 'none', label: '无绑定' },
                  { value: 'MODIFIED', label: '已修改' },
                ] as const"
                :key="opt.value"
                type="button"
                size="xs"
                class="rounded-sm"
                :variant="bindFilter === opt.value ? 'default' : 'outline'"
                @click="bindFilter = opt.value"
              >
                {{ opt.label }}
              </Button>
            </div>
            <div class="flex items-center gap-1">
              <Button
                v-if="templateTree.allGroupIds.length > 0 && !isFilteringBindings"
                type="button"
                variant="ghost"
                size="xs"
                class="h-6 px-1.5 text-[11px]"
                title="全部展开"
                aria-label="全部展开树节点"
                @click="expandAllGroups"
              >
                <ChevronsUpDown class="size-3" />
              </Button>
              <Button
                v-if="templateTree.allGroupIds.length > 0 && !isFilteringBindings"
                type="button"
                variant="ghost"
                size="xs"
                class="h-6 px-1.5 text-[11px]"
                title="全部折叠"
                aria-label="全部折叠树节点"
                @click="collapseAllGroups"
              >
                <ChevronsDownUp class="size-3" />
              </Button>
              <span class="text-[11px] tabular-nums text-muted-foreground">
                {{ filteredTemplateFields.length }} / {{ templateFields.length }}
              </span>
            </div>
          </div>
        </div>

        <InfoNotice
          v-if="templateFields.length === 0"
          tone="neutral"
          description="当前 XFA 模板未发现可配置的字段节点，可切换至「原始 XML」查看模板源码。"
        />

        <InfoNotice
          v-else-if="filteredTemplateFields.length === 0"
          tone="neutral"
          description="当前筛选条件下没有匹配的模板字段。"
        />

        <div v-else ref="bindingListEl" class="space-y-3">
          <TreeRoot
            :items="templateTree.roots"
            :get-key="(node) => node.id"
            :get-children="(node) => node.children"
            :expanded="effectiveExpandedKeys"
            aria-label="XFA 模板层级树"
            class="min-h-[9rem] overflow-y-auto overscroll-contain rounded-md border border-foreground/[0.08] bg-background p-1.5"
            :class="selectedTemplateItem ? 'max-h-[min(22rem,42vh)]' : 'max-h-[min(36rem,62vh)]'"
            @update:expanded="handleExpandedUpdate"
          >
            <template #default="{ flattenItems }">
              <TreeItem
                v-for="node in flattenItems"
                :key="node._id"
                v-bind="node.bind"
                v-slot="{ isExpanded, handleToggle }"
                as-child
              >
                <div
                  v-if="node.value.kind === 'group'"
                  role="treeitem"
                  class="flex cursor-pointer items-center justify-between gap-1.5 rounded-sm py-1 pr-2 text-[12px] text-foreground select-none hover:bg-card/80 focus-visible:outline-2 focus-visible:outline-offset-[-1px] focus-visible:outline-ring"
                  :style="{ paddingLeft: `${(node.level - 1) * 14 + 6}px` }"
                  @select.prevent="handleToggle()"
                  @click="handleToggle()"
                >
                  <div class="flex min-w-0 items-center gap-1.5">
                    <ChevronDown
                      v-if="isExpanded"
                      class="size-3.5 shrink-0 text-muted-foreground"
                    />
                    <ChevronRight v-else class="size-3.5 shrink-0 text-muted-foreground" />
                    <FolderOpen
                      v-if="isExpanded"
                      class="size-3.5 shrink-0 text-amber-600 dark:text-amber-400"
                    />
                    <Folder
                      v-else
                      class="size-3.5 shrink-0 text-amber-600/85 dark:text-amber-400/85"
                    />
                    <span class="truncate font-mono text-[12px] font-medium">
                      {{ node.value.label }}
                    </span>
                  </div>
                  <div class="flex shrink-0 items-center gap-1.5">
                    <span
                      v-if="node.value.modifiedCount > 0"
                      class="inline-flex items-center gap-1 rounded-full bg-amber-500/15 px-1.5 py-0.5 text-[10px] font-medium tabular-nums text-amber-800 dark:text-amber-200"
                    >
                      <span class="size-1.5 rounded-full bg-amber-500" />
                      {{ node.value.modifiedCount }}
                    </span>
                    <span class="text-[10px] tabular-nums text-muted-foreground">
                      {{ node.value.fieldCount }}
                    </span>
                  </div>
                </div>

                <div
                  v-else-if="node.value.field"
                  role="treeitem"
                  :data-template-node="node.value.field.original.nodePath"
                  :aria-selected="selectedTemplateNodePath === node.value.field.original.nodePath"
                  :title="node.value.field.original.somPath || node.value.field.name"
                  class="flex cursor-pointer items-center justify-between gap-2 rounded-sm py-1.5 pr-2 text-left transition-colors focus-visible:outline-2 focus-visible:outline-offset-[-1px] focus-visible:outline-ring"
                  :style="{ paddingLeft: `${(node.level - 1) * 14 + 12}px` }"
                  :class="
                    selectedTemplateNodePath === node.value.field.original.nodePath
                      ? 'bg-primary/10 ring-1 ring-inset ring-primary/35'
                      : 'hover:bg-card/80'
                  "
                  @select.prevent="selectTemplateTreeField(node.value.field)"
                  @click="selectTemplateTreeField(node.value.field)"
                >
                  <div class="min-w-0 flex-1 space-y-0.5">
                    <div class="flex items-center gap-1.5">
                      <span class="truncate text-[12px] font-medium text-foreground">
                        {{
                          node.value.field.original.caption || node.value.field.name || "未命名字段"
                        }}
                      </span>
                      <span
                        v-if="node.value.field.modified"
                        class="size-1.5 shrink-0 rounded-full bg-amber-500"
                        title="已修改"
                      />
                    </div>
                    <p
                      v-if="node.value.field.bindMatch === 'dataRef' && node.value.field.bindRef"
                      class="truncate font-mono text-[10px] text-primary"
                    >
                      ref={{ node.value.field.bindRef }}
                    </p>
                  </div>
                  <div class="flex shrink-0 items-center gap-1">
                    <span
                      class="rounded bg-card px-1 py-0.5 text-[10px] text-muted-foreground ring-1 ring-foreground/[0.08]"
                    >
                      {{
                        uiKindLabels[node.value.field.original.uiKind] ??
                        node.value.field.original.uiKind
                      }}
                    </span>
                    <span
                      class="rounded px-1 py-0.5 text-[10px] font-medium"
                      :class="
                        node.value.field.bindMatch === 'dataRef'
                          ? 'bg-primary/10 text-primary'
                          : node.value.field.bindMatch === 'none'
                            ? 'bg-muted text-muted-foreground'
                            : 'bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                      "
                    >
                      {{ bindMatchBadgeLabels[node.value.field.bindMatch] }}
                    </span>
                  </div>
                </div>
              </TreeItem>
            </template>
          </TreeRoot>

          <div
            v-if="selectedTemplateItem"
            class="space-y-3 rounded-md border border-foreground/[0.08] bg-card p-3.5"
          >
            <div
              class="flex items-start justify-between gap-2 border-b border-foreground/[0.06] pb-2.5"
            >
              <div class="min-w-0 space-y-0.5">
                <p class="truncate text-[13px] font-semibold text-foreground">
                  {{
                    selectedTemplateItem.original.caption ||
                    selectedTemplateItem.name ||
                    "未命名字段"
                  }}
                </p>
                <p class="font-mono text-[10px] break-all text-muted-foreground">
                  {{
                    selectedTemplateItem.original.somPath ||
                    selectedTemplateItem.name ||
                    "对象属性 · Binding"
                  }}
                </p>
              </div>
              <div class="flex shrink-0 items-center gap-1">
                <Button
                  type="button"
                  variant="ghost"
                  size="xs"
                  :disabled="
                    locatingPath ===
                    (selectedTemplateItem.original.somPath || selectedTemplateItem.original.name)
                  "
                  @click="emit('locate-template', selectedTemplateItem.original)"
                >
                  <Crosshair class="size-3" />
                  定位
                </Button>
                <Button
                  v-if="selectedTemplateItem.modified && canEditTemplate"
                  type="button"
                  variant="ghost"
                  size="xs"
                  :disabled="busy"
                  @click="emit('update-binding', selectedTemplateItem.original.nodePath, undefined)"
                >
                  <Undo2 class="size-3" />
                  重置
                </Button>
                <Button
                  type="button"
                  variant="ghost"
                  size="icon"
                  class="size-6"
                  aria-label="收起属性面板"
                  @click="emit('select-template', null)"
                >
                  <X class="size-3.5" />
                </Button>
              </div>
            </div>

            <fieldset :disabled="!canEditTemplate || busy" class="m-0 space-y-2.5 border-0 p-0">
              <div class="space-y-1">
                <label
                  :for="`xfa-name-${selectedTemplateItem.original.nodePath}`"
                  class="block text-[11px] font-medium text-foreground"
                >
                  字段名称 (Name)
                </label>
                <input
                  :id="`xfa-name-${selectedTemplateItem.original.nodePath}`"
                  type="text"
                  :value="selectedTemplateItem.name"
                  placeholder="留空表示匿名字段"
                  class="h-8 w-full rounded-sm border border-input bg-background px-2.5 font-mono text-[12px] text-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring disabled:opacity-60"
                  @input="
                    commitTemplateFieldEdit(selectedTemplateItem, {
                      name: ($event.target as HTMLInputElement).value,
                    })
                  "
                />
                <p
                  v-if="validateFieldName(selectedTemplateItem.name)"
                  class="text-[11px] text-destructive"
                >
                  {{ validateFieldName(selectedTemplateItem.name) }}
                </p>
                <p
                  v-else-if="selectedTemplateItem.name !== selectedTemplateItem.original.name"
                  class="text-[11px] text-muted-foreground"
                >
                  原名称：<code>{{ selectedTemplateItem.original.name || "（空）" }}</code>
                </p>
              </div>

              <div class="space-y-1">
                <label class="block text-[11px] font-medium text-foreground">
                  数据绑定 (Data Binding)
                </label>
                <Select
                  :model-value="selectedTemplateItem.bindMatch"
                  :disabled="!canEditTemplate || busy"
                  @update:model-value="
                    (val) =>
                      selectedTemplateItem &&
                      commitTemplateFieldEdit(selectedTemplateItem, {
                        bindMatch: String(val) as XfaBindMatch,
                      })
                  "
                >
                  <SelectTrigger class="h-8 w-full bg-background text-[12px]">
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    <SelectItem
                      v-for="modeKey in ['once', 'dataRef', 'global', 'none'] as const"
                      :key="modeKey"
                      :value="modeKey"
                      class="text-[12px]"
                    >
                      {{ bindMatchLabels[modeKey] }}
                    </SelectItem>
                  </SelectContent>
                </Select>
              </div>

              <div v-if="selectedTemplateItem.bindMatch === 'dataRef'" class="space-y-1.5">
                <label
                  :for="`xfa-ref-${selectedTemplateItem.original.nodePath}`"
                  class="block text-[11px] font-medium text-foreground"
                >
                  数据引用路径 (Binding Ref)
                </label>
                <input
                  :id="`xfa-ref-${selectedTemplateItem.original.nodePath}`"
                  type="text"
                  :value="selectedTemplateItem.bindRef"
                  placeholder="例如 $.Header.TaxpayerName"
                  class="h-8 w-full rounded-sm border border-input bg-background px-2.5 font-mono text-[12px] text-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring disabled:opacity-60"
                  @input="
                    commitTemplateFieldEdit(selectedTemplateItem, {
                      bindRef: ($event.target as HTMLInputElement).value,
                    })
                  "
                />
                <p v-if="!selectedTemplateItem.bindRef.trim()" class="text-[11px] text-destructive">
                  数据引用模式下必须填写绑定路径。
                </p>

                <div v-if="uniqueDataRefSuggestions.length > 0 && canEditTemplate" class="pt-0.5">
                  <Select
                    :disabled="busy"
                    @update:model-value="
                      (val) =>
                        selectedTemplateItem &&
                        commitTemplateFieldEdit(selectedTemplateItem, {
                          bindRef: String(val),
                        })
                    "
                  >
                    <SelectTrigger
                      class="h-7 w-full bg-background text-[11px] text-muted-foreground"
                    >
                      <SelectValue placeholder="从数据视图选择已有数据路径…" />
                    </SelectTrigger>
                    <SelectContent>
                      <SelectItem
                        v-for="sug in uniqueDataRefSuggestions"
                        :key="sug.ref"
                        :value="sug.ref"
                        class="font-mono text-[11px]"
                      >
                        {{ sug.ref }}{{ sug.preview ? ` (${sug.preview})` : "" }}
                      </SelectItem>
                    </SelectContent>
                  </Select>
                </div>
              </div>

              <div v-if="selectedTemplateItem.bindMatch !== 'none'" class="space-y-1">
                <label
                  :for="`xfa-pattern-${selectedTemplateItem.original.nodePath}`"
                  class="block text-[11px] font-medium text-foreground"
                >
                  数据格式掩码 (Data Pattern)
                </label>
                <input
                  :id="`xfa-pattern-${selectedTemplateItem.original.nodePath}`"
                  type="text"
                  :value="selectedTemplateItem.dataPattern"
                  placeholder="可选，如 date{YYYY-MM-DD} 或 num{z,zz9.99}"
                  class="h-8 w-full rounded-sm border border-input bg-background px-2.5 font-mono text-[12px] text-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring disabled:opacity-60"
                  @input="
                    commitTemplateFieldEdit(selectedTemplateItem, {
                      dataPattern: ($event.target as HTMLInputElement).value,
                    })
                  "
                />
              </div>

              <div v-if="selectedTemplateItem.original.editableValue" class="space-y-1">
                <label
                  :for="`xfa-default-${selectedTemplateItem.original.nodePath}`"
                  class="block text-[11px] font-medium text-foreground"
                >
                  模板默认值 (Default Value)
                </label>
                <input
                  :id="`xfa-default-${selectedTemplateItem.original.nodePath}`"
                  type="text"
                  :value="selectedTemplateItem.defaultValue"
                  placeholder="为空表示不设默认值"
                  class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] text-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring disabled:opacity-60"
                  @input="
                    commitTemplateFieldEdit(selectedTemplateItem, {
                      defaultValue: ($event.target as HTMLInputElement).value,
                    })
                  "
                />
              </div>
            </fieldset>
          </div>

          <p
            v-else
            class="rounded-md border border-dashed border-input px-3 py-3 text-center text-[11px] text-muted-foreground"
          >
            点击上方层次树中的字段或左侧画布上的控件，即可查看和编辑其绑定属性。
          </p>
        </div>
      </template>

      <template v-else-if="mode === 'entries'">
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
          description="未从 datasets 中解析出结构化业务字段，可切换至「模板绑定」或「原始 XML」查看。"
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
