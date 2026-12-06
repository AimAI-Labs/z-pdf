<script setup lang="ts">
import {
  ChevronDown,
  ChevronRight,
  ChevronsDownUp,
  ChevronsUpDown,
  Download,
  Folder,
  FolderOpen,
  RotateCcw,
  Save,
  Search,
  X,
} from "@lucide/vue";
import { TreeItem, TreeRoot } from "reka-ui";
import { computed, nextTick, ref, useTemplateRef, watch } from "vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import type { PdfXfaResult, XfaBindMatch, XfaBindingChange, XfaTemplateField } from "../api";
import { buildTemplateTree, type EffectiveTemplateField } from "../xfaTemplateTree";
import XfaBindingPropertyForm from "./XfaBindingPropertyForm.vue";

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

const bindMatchBadgeLabels: Record<XfaBindMatch, string> = {
  once: "按名称",
  dataRef: "数据引用",
  global: "全局",
  none: "无绑定",
};

const props = defineProps<{
  xfa: PdfXfaResult;
  canEditTemplate?: boolean;
  editDisabledReason?: string;
  busy?: boolean;
  bindingDraft: ReadonlyMap<string, XfaBindingChange>;
  selectedTemplateNodePath?: string | null;
  locatingPath?: string;
}>();

const emit = defineEmits<{
  "locate-template": [XfaTemplateField];
  "select-template": [nodePath: string | null];
  "update-binding": [nodePath: string, change: XfaBindingChange | undefined];
  "reset-bindings": [];
  "apply-bindings": [exportAfter: boolean];
}>();

const bindingListEl = useTemplateRef<HTMLDivElement>("bindingListEl");
const bindQuery = ref("");
const bindFilter = ref<BindFilter>("ALL");
const expandedGroupIds = ref<string[]>([]);

const templateFields = computed(() => props.xfa.templateFields ?? []);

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

const uniqueDataRefSuggestions = computed(() => {
  const entries = props.xfa.entries ?? [];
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

watch(
  () => props.xfa,
  () => {
    bindQuery.value = "";
    bindFilter.value = "ALL";
    expandedGroupIds.value = buildTemplateTree(effectiveFields.value).defaultExpandedIds;
  },
  { immediate: true },
);

watch(
  () => props.selectedTemplateNodePath,
  async (nodePath) => {
    if (!nodePath) return;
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
  { immediate: true },
);

function handleExpandedUpdate(keys: string[]) {
  if (!isFilteringBindings.value) {
    expandedGroupIds.value = keys;
  }
}

function selectTemplateTreeField(field: EffectiveTemplateField) {
  emit("select-template", field.original.nodePath);
  emit("locate-template", field.original);
}
</script>

<template>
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
        :disabled="!xfa.templateEditable || busy || (bindingDraft.size > 0 && !canEditTemplate)"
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
          @click="expandedGroupIds = [...templateTree.allGroupIds]"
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
          @click="expandedGroupIds = []"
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
              <ChevronDown v-if="isExpanded" class="size-3.5 shrink-0 text-muted-foreground" />
              <ChevronRight v-else class="size-3.5 shrink-0 text-muted-foreground" />
              <FolderOpen
                v-if="isExpanded"
                class="size-3.5 shrink-0 text-amber-600 dark:text-amber-400"
              />
              <Folder v-else class="size-3.5 shrink-0 text-amber-600/85 dark:text-amber-400/85" />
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
                  {{ node.value.field.original.caption || node.value.field.name || "未命名字段" }}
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
                  uiKindLabels[node.value.field.original.uiKind] ?? node.value.field.original.uiKind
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

    <XfaBindingPropertyForm
      v-if="selectedTemplateItem"
      :item="selectedTemplateItem"
      :can-edit-template="canEditTemplate"
      :busy="busy"
      :locating-path="locatingPath"
      :data-ref-suggestions="uniqueDataRefSuggestions"
      @locate="emit('locate-template', $event)"
      @close="emit('select-template', null)"
      @update-binding="(path, change) => emit('update-binding', path, change)"
    />

    <p
      v-else
      class="rounded-md border border-dashed border-input px-3 py-3 text-center text-[11px] text-muted-foreground"
    >
      点击上方层次树中的字段或左侧画布上的控件，即可查看和编辑其绑定属性。
    </p>
  </div>
</template>
