<script setup lang="ts">
import { FileUp, Image, X } from "@lucide/vue";
import { computed, ref, useTemplateRef, watch } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import ParsedControlChecklist from "./components/ParsedControlChecklist.vue";
import TargetFolderPicker from "./components/TargetFolderPicker.vue";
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

const folderPicker = useTemplateRef<InstanceType<typeof TargetFolderPicker>>("folderPicker");
const selectedFolderId = ref("");
const selectedIds = ref<Set<string>>(new Set());
const attachBackground = ref(false);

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
      folderPicker.value?.resetInline();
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

const allControls = computed(() => props.template?.controls ?? []);
const selectedControls = computed(() =>
  allControls.value.filter((item) => selectedIds.value.has(item.tempId)),
);
const sourceBadge = computed(() =>
  props.template ? SOURCE_META[props.template.source] : SOURCE_META.ACROFORM,
);

function toggleAll() {
  if (allControls.value.length > 0 && selectedControls.value.length === allControls.value.length) {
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
  if (!open) emit("close");
}
</script>

<template>
  <Dialog :open="open" @update:open="handleOpenChange">
    <DialogContent class="max-w-[min(48rem,calc(100%-2rem))] p-0">
      <div
        v-if="template"
        class="flex max-h-[86dvh] flex-col overflow-y-auto max-sm:[&>div]:px-4 max-sm:[&>div]:shrink-0"
      >
        <div
          class="flex items-start justify-between gap-3 border-b border-foreground/[0.06] px-6 py-5"
        >
          <div class="flex min-w-0 items-center gap-3">
            <div
              class="hidden size-11 shrink-0 items-center justify-center rounded-lg bg-primary/[0.08] text-primary sm:flex"
            >
              <FileUp class="size-5" />
            </div>
            <div class="min-w-0 space-y-0.5">
              <div class="flex flex-wrap items-center gap-2">
                <DialogTitle
                  class="font-display text-[17px] font-semibold tracking-[-0.025em] sm:text-[19px]"
                >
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
              class="flex size-8 shrink-0 items-center justify-center rounded-full text-muted-foreground transition-colors duration-150 hover:bg-accent hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring"
              aria-label="关闭弹窗"
            >
              <X class="size-4" />
            </button>
          </DialogClose>
        </div>

        <div
          class="flex flex-wrap items-center justify-between gap-2.5 border-b border-foreground/[0.06] bg-secondary/40 px-6 py-3"
        >
          <div class="flex flex-wrap items-center gap-2.5">
            <span class="text-[12px] font-medium text-muted-foreground">拆分模式</span>
            <div class="inline-flex rounded-full bg-muted p-0.5">
              <button
                type="button"
                :disabled="reparsing"
                :class="[
                  'rounded-full border px-3 py-1 text-[12px] font-medium tracking-[-0.01em] transition-colors duration-150 disabled:opacity-60',
                  parseMode === 'AUTO'
                    ? 'border-foreground/[0.06] bg-card text-foreground shadow-[0_1px_2px_rgb(0_0_0/0.08)]'
                    : 'border-transparent text-muted-foreground hover:text-foreground',
                ]"
                @click="parseMode !== 'AUTO' && emit('change-mode', 'AUTO')"
              >
                智能字段拆分
              </button>
              <button
                type="button"
                :disabled="reparsing"
                :class="[
                  'rounded-full border px-3 py-1 text-[12px] font-medium tracking-[-0.01em] transition-colors duration-150 disabled:opacity-60',
                  parseMode === 'TABLE_CELLS'
                    ? 'border-foreground/[0.06] bg-card text-foreground shadow-[0_1px_2px_rgb(0_0_0/0.08)]'
                    : 'border-transparent text-muted-foreground hover:text-foreground',
                ]"
                @click="parseMode !== 'TABLE_CELLS' && emit('change-mode', 'TABLE_CELLS')"
              >
                按表格框线拆分
              </button>
            </div>
          </div>
          <span v-if="reparsing" class="text-[12px] font-medium text-primary">正在重新拆解…</span>
          <span v-else class="text-[12px] text-muted-foreground">
            {{
              parseMode === "TABLE_CELLS"
                ? "按闭合表格框线拆为整体区块，保留格内文字与填写项"
                : "逐个拆解表单域、复选框与下划线字段"
            }}
          </span>
        </div>

        <div
          v-if="template.notice"
          class="border-b border-foreground/[0.06] bg-primary/[0.04] px-6 py-2.5 text-[12px] leading-relaxed text-foreground/80"
        >
          {{ template.notice }}
        </div>

        <TargetFolderPicker
          v-if="allControls.length > 0"
          ref="folderPicker"
          v-model:selected-folder-id="selectedFolderId"
          :folders="folders"
          @create-folder="emit('create-folder', $event)"
        />

        <ParsedControlChecklist
          :template="template"
          :selected-ids="selectedIds"
          :reparsing="reparsing"
          @toggle-all="toggleAll"
          @toggle-one="toggleOne"
          @change-mode="emit('change-mode', $event)"
        />

        <div
          class="flex flex-wrap items-center justify-between gap-3 border-t border-foreground/[0.06] bg-secondary/30 px-6 py-4"
        >
          <label
            v-if="allControls.length > 0"
            class="flex cursor-pointer items-center gap-2 text-[13px] tracking-[-0.01em] text-foreground"
          >
            <input v-model="attachBackground" type="checkbox" class="size-4 accent-primary" />
            铺入画布时附带原 PDF 参考底图（仅内存预览）
          </label>
          <p v-else class="text-[13px] text-muted-foreground">
            参考底图仅存在浏览器内存中，不会写入 IndexedDB 或服务端
          </p>

          <div
            class="flex flex-wrap items-center justify-end gap-1.5 max-sm:w-full max-sm:[&>button]:min-h-11 max-sm:[&>button:last-child]:grow"
          >
            <Button
              type="button"
              variant="ghost"
              size="sm"
              class="rounded-full"
              @click="emit('close')"
            >
              取消
            </Button>
            <template v-if="allControls.length > 0">
              <Button
                type="button"
                variant="secondary-pill"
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
