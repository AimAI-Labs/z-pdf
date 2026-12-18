<script setup lang="ts">
import { FileUp, Image, X } from "@lucide/vue";
import { computed, ref, useTemplateRef, watch } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import { SPLIT_MODES } from "./composerUi";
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
}>();

const emit = defineEmits<{
  close: [];
  "create-folder": [name: string];
  "use-background-only": [];
  save: [
    payload: {
      folderId: string;
      controls: ParsedPdfControl[];
      mode: ParseMode;
      applyToCanvas: boolean;
      attachBackground: boolean;
    },
  ];
}>();

const folderPicker = useTemplateRef<InstanceType<typeof TargetFolderPicker>>("folderPicker");
const dialogBody = useTemplateRef<HTMLDivElement>("dialogBody");
const selectedFolderId = ref("");
const mode = ref<ParseMode>("AUTO");
const selectedIds = ref<Record<ParseMode, Set<string>>>({
  AUTO: new Set(),
  TABLE_CELLS: new Set(),
});
const backgrounds = ref({ AUTO: false, TABLE_CELLS: false });
const groups = computed(() => ({
  AUTO: props.template?.controls ?? [],
  TABLE_CELLS: props.template?.tableCells?.controls ?? [],
}));
const activePages = computed(() => {
  const template = props.template;
  if (!template) return [];
  return mode.value === "TABLE_CELLS" && template.tableCells
    ? template.tableCells.pages
    : template.pages;
});
const total = computed(() => groups.value.AUTO.length + groups.value.TABLE_CELLS.length);
const selectedCount = computed(
  () => selectedIds.value.AUTO.size + selectedIds.value.TABLE_CELLS.size,
);
const activeCount = computed(() => selectedIds.value[mode.value].size);

let resizeAnimation: Animation | undefined;
watch([mode, dialogBody], ([, body], [, previousBody], cleanup) => {
  // Capture the visible height before cancelling an interrupted transition.
  const from = body?.offsetHeight;
  resizeAnimation?.cancel();
  resizeAnimation = undefined;
  if (
    !body ||
    body !== previousBody ||
    !from ||
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  )
    return;

  // Reka mounts the incoming panel after Vue's first DOM update.
  const frame = requestAnimationFrame(() => {
    const to = body.offsetHeight;
    if (from === to || !to) return;
    resizeAnimation = body.animate(
      { height: [`${from}px`, `${to}px`] },
      { duration: 240, easing: "cubic-bezier(0.2, 0, 0, 1)" },
    );
  });
  cleanup(() => cancelAnimationFrame(frame));
});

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
    if (!isOpen) return;
    selectedFolderId.value = props.activeFolderId || props.folders[0]?.id || "";
    mode.value =
      groups.value.AUTO.length || !groups.value.TABLE_CELLS.length ? "AUTO" : "TABLE_CELLS";
    for (const { value } of SPLIT_MODES) {
      selectedIds.value[value] = new Set(groups.value[value].map((item) => item.tempId));
    }
    backgrounds.value = { AUTO: props.template?.source === "LAYOUT_INFERRED", TABLE_CELLS: false };
    folderPicker.value?.resetInline();
  },
);

const sourceBadge = computed(() =>
  mode.value === "TABLE_CELLS" && props.template?.tableCells
    ? SOURCE_META.TABLE_CELLS
    : SOURCE_META[props.template?.source ?? "IMAGE_ONLY"],
);

function toggleAll() {
  const items = groups.value[mode.value];
  selectedIds.value[mode.value] =
    activeCount.value === items.length ? new Set() : new Set(items.map((item) => item.tempId));
}

function toggleOne(tempId: string) {
  const ids = selectedIds.value[mode.value];
  if (ids.has(tempId)) ids.delete(tempId);
  else ids.add(tempId);
}

function handleSave(applyToCanvas: boolean) {
  if (!selectedFolderId.value || !selectedCount.value || (applyToCanvas && !activeCount.value))
    return;
  const controls = SPLIT_MODES.flatMap(({ value }) =>
    groups.value[value].filter((item) => selectedIds.value[value].has(item.tempId)),
  );
  emit("save", {
    folderId: selectedFolderId.value,
    controls,
    mode: activeCount.value ? mode.value : selectedIds.value.AUTO.size ? "AUTO" : "TABLE_CELLS",
    applyToCanvas,
    attachBackground: applyToCanvas && backgrounds.value[mode.value],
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
        ref="dialogBody"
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
                {{ template.filename }} · {{ activePages.length }} 页 ·
                {{ activePages[0] ? `${activePages[0].width}×${activePages[0].height} pt · ` : "" }}
                共识别 {{ total }} 个控件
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

        <TargetFolderPicker
          v-if="total > 0"
          ref="folderPicker"
          v-model:selected-folder-id="selectedFolderId"
          :folders="folders"
          @create-folder="emit('create-folder', $event)"
        />

        <Tabs v-if="total" v-model="mode" class="flex min-h-0 flex-1 flex-col max-sm:flex-none">
          <div class="shrink-0 space-y-2 px-6 pt-4 max-sm:px-4">
            <TabsList aria-label="模板拆分结果">
              <TabsTrigger v-for="tab in SPLIT_MODES" :key="tab.value" :value="tab.value">
                {{ tab.label }}
                <span class="text-xs tabular-nums text-muted-foreground">
                  {{ selectedIds[tab.value].size }}/{{ groups[tab.value].length }}
                </span>
              </TabsTrigger>
            </TabsList>
            <p class="text-xs text-muted-foreground">
              保存两个标签页中勾选的控件，仅将当前标签页的勾选项铺入画布。
            </p>
            <p v-if="!template.tableCells" class="text-xs text-muted-foreground">
              表格框线解析暂不可用，已保留智能字段。
            </p>
          </div>
          <div class="relative flex min-h-0 flex-1 flex-col overflow-clip max-sm:flex-none">
            <TabsContent
              v-for="tab in SPLIT_MODES"
              :key="tab.value"
              :value="tab.value"
              :inert="tab.value !== mode"
              class="flex min-h-0 flex-1 flex-col max-sm:flex-none data-[state=inactive]:absolute data-[state=inactive]:inset-0 data-[state=inactive]:animate-out data-[state=inactive]:fade-out-0 data-[state=inactive]:duration-100 data-[state=active]:duration-200 motion-reduce:animate-none!"
              :class="
                tab.value === 'AUTO'
                  ? 'data-[state=active]:slide-in-from-left-2'
                  : 'data-[state=active]:slide-in-from-right-2'
              "
            >
              <ParsedControlChecklist
                :controls="groups[tab.value]"
                :selected-ids="selectedIds[tab.value]"
                :empty-message="
                  tab.value === 'AUTO'
                    ? '未识别到独立字段，可查看表格框线。'
                    : template.tableCells
                      ? '未检测到闭合表格框线。'
                      : '请检查解析服务后重新导入。'
                "
                @toggle-all="toggleAll"
                @toggle-one="toggleOne"
              />
            </TabsContent>
          </div>
        </Tabs>
        <p v-else class="px-6 py-8 text-sm text-muted-foreground">
          {{
            template.tableCells
              ? "未识别到智能字段或闭合表格框线。"
              : "未识别到智能字段，表格框线解析暂不可用。"
          }}
          可将 PDF 作为参考底图载入画布。
        </p>

        <div
          class="flex flex-wrap items-center justify-between gap-3 border-t border-foreground/[0.06] bg-secondary/30 px-6 py-4"
        >
          <label
            v-if="groups[mode].length"
            class="flex cursor-pointer items-center gap-2 text-[13px] tracking-[-0.01em] text-foreground"
          >
            <input v-model="backgrounds[mode]" type="checkbox" class="size-4 accent-primary" />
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
            <Button
              v-if="total > 0"
              type="button"
              variant="secondary-pill"
              size="sm"
              :disabled="selectedCount === 0 || !selectedFolderId"
              @click="handleSave(false)"
            >
              仅存入文件夹 ({{ selectedCount }})
            </Button>
            <Button
              v-if="groups[mode].length"
              type="button"
              variant="default"
              size="sm"
              :disabled="activeCount === 0 || !selectedFolderId"
              @click="handleSave(true)"
            >
              保存 {{ selectedCount }} 项并铺入 {{ activeCount }} 项
            </Button>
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
