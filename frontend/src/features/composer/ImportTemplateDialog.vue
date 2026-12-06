<script setup lang="ts">
import { CheckSquare, FileUp, FolderPlus, Image, Square, X } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import { CONTROL_KIND_META } from "./presets";
import type {
  ParsedPdfControl,
  ParsedPdfTemplate,
  ParseMode,
  ParseSource,
  ProjectFolder,
} from "./types";

const props = defineProps<{
  open: boolean;
  template: ParsedPdfTemplate | null;
  folders: ProjectFolder[];
  activeFolderId: string;
  parseMode: ParseMode;
  reparsing?: boolean;
}>();

const emit = defineEmits<{
  close: [];
  "create-folder": [name: string];
  "use-background-only": [];
  "change-mode": [mode: ParseMode];
  save: [
    payload: {
      folderId: string;
      controls: ParsedPdfControl[];
      applyToCanvas: boolean;
      attachBackground: boolean;
    },
  ];
}>();

const selectedFolderId = ref("");
const selectedIds = ref<Set<string>>(new Set());
const attachBackground = ref(false);
const creatingInlineFolder = ref(false);
const inlineFolderName = ref("");
const inlineError = ref("");

const SOURCE_META: Record<ParseSource, { label: string; tone: "ok" | "warn" }> = {
  ACROFORM: { label: "标准 AcroForm", tone: "ok" },
  XFA: { label: "XFA 表单", tone: "ok" },
  LAYOUT_INFERRED: { label: "版面智能拆解", tone: "ok" },
  TABLE_CELLS: { label: "表格框线拆分", tone: "ok" },
  IMAGE_ONLY: { label: "纯图形 / 扫描件", tone: "warn" },
};

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      selectedFolderId.value = props.activeFolderId || props.folders[0]?.id || "";
      selectedIds.value = new Set((props.template?.controls ?? []).map((item) => item.tempId));
      attachBackground.value = props.template?.source === "LAYOUT_INFERRED";
      creatingInlineFolder.value = false;
      inlineFolderName.value = "";
      inlineError.value = "";
    }
  },
);

watch(
  () => props.template,
  (tpl) => {
    selectedIds.value = new Set((tpl?.controls ?? []).map((item) => item.tempId));
    attachBackground.value = tpl?.source === "LAYOUT_INFERRED";
  },
);

watch(
  () => props.folders,
  (nextFolders) => {
    if (nextFolders.length === 0) return;
    const exists = nextFolders.some((f) => f.id === selectedFolderId.value);
    if (!exists) {
      selectedFolderId.value = nextFolders[nextFolders.length - 1]?.id ?? "";
    }
  },
  { deep: true },
);

const allControls = computed(() => props.template?.controls ?? []);
const selectedControls = computed(() =>
  allControls.value.filter((item) => selectedIds.value.has(item.tempId)),
);
const allSelected = computed(
  () => allControls.value.length > 0 && selectedControls.value.length === allControls.value.length,
);
const sourceBadge = computed(() =>
  props.template ? SOURCE_META[props.template.source] : SOURCE_META.ACROFORM,
);

function toggleAll() {
  if (allSelected.value) {
    selectedIds.value = new Set();
  } else {
    selectedIds.value = new Set(allControls.value.map((item) => item.tempId));
  }
}

function toggleOne(tempId: string) {
  const next = new Set(selectedIds.value);
  if (next.has(tempId)) next.delete(tempId);
  else next.add(tempId);
  selectedIds.value = next;
}

function submitInlineFolder() {
  const trimmed = inlineFolderName.value.trim();
  if (!trimmed) {
    inlineError.value = "请输入新文件夹名称";
    return;
  }
  inlineError.value = "";
  emit("create-folder", trimmed);
  inlineFolderName.value = "";
  creatingInlineFolder.value = false;
}

function handleSave(applyToCanvas: boolean) {
  if (!selectedFolderId.value || selectedControls.value.length === 0) return;
  emit("save", {
    folderId: selectedFolderId.value,
    controls: selectedControls.value,
    applyToCanvas,
    attachBackground: applyToCanvas && attachBackground.value,
  });
}

function handleOpenChange(open: boolean) {
  if (!open) {
    emit("close");
  }
}
</script>

<template>
  <Dialog :open="open" @update:open="handleOpenChange">
    <DialogContent class="max-w-[min(48rem,calc(100%-2rem))] p-0">
      <div v-if="template" class="flex max-h-[86dvh] flex-col">
        <div class="flex items-start justify-between gap-3 border-b border-border px-6 py-4">
          <div class="flex items-center gap-3 min-w-0">
            <div
              class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-primary/10 text-primary"
            >
              <FileUp class="size-4.5" />
            </div>
            <div class="min-w-0">
              <div class="flex flex-wrap items-center gap-2">
                <DialogTitle class="text-[17px] font-semibold tracking-[-0.018em]">
                  导入 PDF 模板并拆分表单控件
                </DialogTitle>
                <StatusBadge :tone="sourceBadge.tone">{{ sourceBadge.label }}</StatusBadge>
              </div>
              <DialogDescription class="truncate text-[12px] text-muted-foreground">
                {{ template.filename }} · {{ template.pageCount }} 页 ·
                {{
                  template.pages[0]
                    ? `${template.pages[0].width}×${template.pages[0].height} pt · `
                    : ""
                }}
                共识别 {{ allControls.length }} 个控件
              </DialogDescription>
            </div>
          </div>
          <DialogClose as-child>
            <button
              type="button"
              class="flex size-7 items-center justify-center rounded-md text-muted-foreground hover:bg-accent hover:text-foreground"
              aria-label="关闭弹窗"
            >
              <X class="size-4" />
            </button>
          </DialogClose>
        </div>

        <div
          class="flex flex-wrap items-center justify-between gap-2 border-b border-border bg-secondary/50 px-6 py-2.5"
        >
          <div class="flex items-center gap-2">
            <span class="text-[12px] font-medium text-muted-foreground">拆分模式</span>
            <div class="inline-flex rounded-sm border border-input bg-card p-0.5">
              <button
                type="button"
                :disabled="reparsing"
                :class="[
                  'rounded-xs px-2.5 py-1 text-[12px] transition-colors disabled:opacity-60',
                  parseMode === 'AUTO'
                    ? 'bg-primary text-primary-foreground font-medium'
                    : 'text-foreground hover:bg-muted',
                ]"
                @click="parseMode !== 'AUTO' && emit('change-mode', 'AUTO')"
              >
                智能字段拆分
              </button>
              <button
                type="button"
                :disabled="reparsing"
                :class="[
                  'rounded-xs px-2.5 py-1 text-[12px] transition-colors disabled:opacity-60',
                  parseMode === 'TABLE_CELLS'
                    ? 'bg-primary text-primary-foreground font-medium'
                    : 'text-foreground hover:bg-muted',
                ]"
                @click="parseMode !== 'TABLE_CELLS' && emit('change-mode', 'TABLE_CELLS')"
              >
                按表格框线拆分
              </button>
            </div>
          </div>
          <span v-if="reparsing" class="text-[12px] text-primary">正在重新拆解…</span>
          <span v-else class="text-[11px] text-muted-foreground">
            {{
              parseMode === "TABLE_CELLS"
                ? "按闭合表格框线拆为整体区块，保留格内文字与填写项"
                : "逐个拆解表单域、复选框与下划线字段"
            }}
          </span>
        </div>

        <div
          v-if="template.notice"
          class="border-b border-border bg-primary/[0.04] px-6 py-2 text-[12px] text-foreground/85"
        >
          {{ template.notice }}
        </div>

        <div
          v-if="allControls.length > 0"
          class="border-b border-border bg-secondary/70 px-6 py-3.5 space-y-2.5"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex items-center gap-2 min-w-0 flex-1">
              <label
                for="import-target-folder"
                class="shrink-0 text-[13px] font-medium text-foreground"
              >
                保存至项目文件夹
              </label>
              <select
                id="import-target-folder"
                v-model="selectedFolderId"
                class="h-8 min-w-[12rem] flex-1 max-w-xs rounded-sm border border-input bg-card px-2.5 text-[13px] text-foreground focus-visible:outline-2 focus-visible:outline-ring"
              >
                <option v-for="folder in folders" :key="folder.id" :value="folder.id">
                  {{ folder.name }}
                </option>
              </select>
            </div>
            <Button
              type="button"
              variant="outline"
              size="xs"
              @click="creatingInlineFolder = !creatingInlineFolder"
            >
              <FolderPlus class="size-3.5" />
              新建文件夹
            </Button>
          </div>

          <div v-if="creatingInlineFolder" class="flex flex-wrap items-center gap-2 pt-0.5">
            <input
              v-model="inlineFolderName"
              type="text"
              maxlength="48"
              placeholder="输入新项目文件夹名称"
              class="h-8 min-w-[13rem] flex-1 rounded-sm border border-input bg-card px-2.5 text-[13px] focus-visible:outline-2 focus-visible:outline-ring"
              @keydown.enter.prevent="submitInlineFolder"
            />
            <Button type="button" variant="default" size="xs" @click="submitInlineFolder">
              确认创建
            </Button>
            <Button type="button" variant="ghost" size="xs" @click="creatingInlineFolder = false">
              取消
            </Button>
            <span v-if="inlineError" class="text-[12px] text-destructive">{{ inlineError }}</span>
          </div>
        </div>

        <div class="min-h-0 flex-1 overflow-y-auto px-6 py-4">
          <div
            v-if="allControls.length === 0"
            class="flex flex-col items-center justify-center gap-3 rounded-lg border border-dashed border-border bg-secondary/40 px-6 py-10 text-center"
          >
            <div
              class="flex size-11 items-center justify-center rounded-full bg-primary/10 text-primary"
            >
              <Image class="size-5" />
            </div>
            <div class="space-y-1">
              <p class="text-[15px] font-semibold text-foreground">
                {{
                  template.source === "TABLE_CELLS"
                    ? "未检测到闭合表格框线"
                    : "该 PDF 为纯图片扫描件或未含可拆分文本/线条"
                }}
              </p>
              <p class="max-w-lg text-[12px] leading-relaxed text-muted-foreground">
                {{
                  template.source === "TABLE_CELLS"
                    ? "当前页面未形成闭合的矢量表格框线，可切换回「智能字段拆分」，或将页面按原尺寸载入为画布参考底图。"
                    : `可以将此 PDF 的 ${template.pageCount} 个页面按原尺寸直接铺为画布参考底图（仅驻留当前页面内存，不写入磁盘），对照底图拖放预设控件即可完成复刻并存入项目文件夹。`
                }}
              </p>
            </div>
            <Button
              v-if="template.source === 'TABLE_CELLS'"
              type="button"
              variant="outline"
              size="xs"
              :disabled="reparsing"
              @click="emit('change-mode', 'AUTO')"
            >
              切换回「智能字段拆分」
            </Button>
          </div>

          <template v-else>
            <div class="mb-3 flex flex-wrap items-center justify-between gap-2">
              <button
                type="button"
                class="inline-flex items-center gap-1.5 text-[13px] font-medium text-primary hover:underline"
                @click="toggleAll"
              >
                <CheckSquare v-if="allSelected" class="size-4" />
                <Square v-else class="size-4" />
                {{ allSelected ? "取消全选" : "全选拆分控件" }}
              </button>
              <span class="text-[12px] text-muted-foreground tabular-nums">
                已选择 {{ selectedControls.length }} / {{ allControls.length }} 项
              </span>
            </div>

            <ul class="divide-y divide-border rounded-lg border border-border bg-card">
              <li
                v-for="item in allControls"
                :key="item.tempId"
                class="flex items-center gap-3 px-3.5 py-2.5 hover:bg-muted/60"
              >
                <input
                  :id="`parsed-${item.tempId}`"
                  type="checkbox"
                  :checked="selectedIds.has(item.tempId)"
                  class="size-4 accent-primary cursor-pointer"
                  @change="toggleOne(item.tempId)"
                />
                <label
                  :for="`parsed-${item.tempId}`"
                  class="flex min-w-0 flex-1 cursor-pointer items-center justify-between gap-3"
                >
                  <div class="min-w-0 space-y-0.5">
                    <div class="flex items-center gap-2">
                      <span
                        :class="[
                          'inline-flex shrink-0 items-center rounded border px-1.5 py-0.5 text-[11px] font-medium',
                          CONTROL_KIND_META[item.kind].badgeClass,
                        ]"
                      >
                        {{ CONTROL_KIND_META[item.kind].shortLabel }}
                      </span>
                      <span class="truncate text-[13px] font-medium text-foreground">
                        {{ item.label }}
                      </span>
                      <StatusBadge v-if="item.required" tone="warn">必填</StatusBadge>
                    </div>
                    <p class="truncate font-mono text-[11px] text-muted-foreground">
                      字段名: {{ item.name }}
                      <span v-if="item.kind === 'TABLE_BLOCK'">
                        · 含 {{ item.blockTexts?.length ?? 0 }} 段文字 ·
                        {{ item.blockFields?.length ?? 0 }} 个填报项
                      </span>
                      <span v-else-if="item.options?.length">
                        · {{ item.options.length }} 个选项
                      </span>
                    </p>
                  </div>

                  <div class="shrink-0 text-right text-[11px] tabular-nums text-muted-foreground">
                    <div>第 {{ item.pageNumber }} 页</div>
                    <div>{{ Math.round(item.width) }}×{{ Math.round(item.height) }} pt</div>
                  </div>
                </label>
              </li>
            </ul>
          </template>
        </div>

        <div
          class="flex flex-wrap items-center justify-between gap-3 border-t border-border bg-card px-6 py-3.5"
        >
          <label
            v-if="allControls.length > 0"
            class="flex cursor-pointer items-center gap-2 text-[12px] text-foreground"
          >
            <input v-model="attachBackground" type="checkbox" class="size-3.5 accent-primary" />
            铺入画布时附带原 PDF 参考底图（仅内存预览）
          </label>
          <p v-else class="text-[12px] text-muted-foreground">
            参考底图仅存在浏览器内存中，不会写入 IndexedDB 或服务端
          </p>

          <div class="flex items-center gap-2">
            <Button type="button" variant="outline" size="sm" @click="emit('close')">取消</Button>
            <template v-if="allControls.length > 0">
              <Button
                type="button"
                variant="secondary"
                size="sm"
                :disabled="selectedControls.length === 0 || !selectedFolderId"
                @click="handleSave(false)"
              >
                仅存入文件夹 ({{ selectedControls.length }})
              </Button>
              <Button
                type="button"
                variant="default"
                size="sm"
                :disabled="selectedControls.length === 0 || !selectedFolderId"
                @click="handleSave(true)"
              >
                存入并铺入画布
              </Button>
            </template>
            <Button
              v-else
              type="button"
              variant="default"
              size="sm"
              @click="emit('use-background-only')"
            >
              <Image class="size-3.5" />
              作为画布参考底图载入
            </Button>
          </div>
        </div>
      </div>
    </DialogContent>
  </Dialog>
</template>
