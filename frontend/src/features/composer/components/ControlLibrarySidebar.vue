<script setup lang="ts">
import {
  FileUp,
  FolderOpen,
  LayoutGrid,
  Pencil,
  Plus,
  Search,
  Sparkles,
  Trash2,
} from "@lucide/vue";
import { Button } from "@/components/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { CONTROL_DRAG_MIME } from "../controlFactory";
import { SECTION_TITLE_CLASS, SPLIT_MODES } from "../composerUi";
import type { PresetControlDefinition } from "../presets";
import type { ParseMode, ProjectFolder, SavedControl } from "../types";
import ControlKindBadge from "./ControlKindBadge.vue";

const libraryTab = defineModel<string>("libraryTab", { required: true });
const controlTab = defineModel<ParseMode>("controlTab", { required: true });
const searchKeyword = defineModel<string>("searchKeyword", { required: true });

defineProps<{
  folders: readonly ProjectFolder[];
  folderCounts: Record<string, number>;
  activeFolderId: string;
  controlsByMode: Record<ParseMode, readonly SavedControl[]>;
  filteredPresets: readonly PresetControlDefinition[];
}>();

const emit = defineEmits<{
  "select-folder": [folderId: string];
  "create-folder": [];
  "clear-database": [];
  "rename-folder": [folder: ProjectFolder];
  "delete-folder": [folder: ProjectFolder];
  "apply-all": [];
  "import-template": [];
  "add-saved": [ctrl: SavedControl];
  "remove-saved": [ctrl: SavedControl];
  "add-preset": [preset: PresetControlDefinition];
  "save-preset": [preset: PresetControlDefinition];
}>();

function handleDragStart(event: DragEvent, kind: "saved" | "preset", key: string) {
  if (!event.dataTransfer) return;
  event.dataTransfer.setData(CONTROL_DRAG_MIME, JSON.stringify({ kind, key }));
  event.dataTransfer.effectAllowed = "copy";
}
</script>

<template>
  <aside
    class="flex min-h-0 w-[20rem] shrink-0 flex-col border-r border-border bg-card max-[1100px]:w-full max-[1100px]:border-r-0 max-[1100px]:overflow-y-auto max-[1100px]:[&_button]:min-h-10 max-[1100px]:[&_button]:min-w-10"
  >
    <Tabs v-model="libraryTab" class="flex min-h-0 flex-1 flex-col max-[1100px]:min-h-[32rem]">
      <div class="shrink-0 space-y-3 px-4 pt-4 pb-3">
        <TabsList aria-label="控件来源" class="w-full">
          <TabsTrigger value="project" class="flex-1 gap-1.5">
            <FolderOpen class="size-3.5" />
            项目控件库
          </TabsTrigger>
          <TabsTrigger value="preset" class="flex-1 gap-1.5">
            <Sparkles class="size-3.5" />
            预设控件
          </TabsTrigger>
        </TabsList>

        <div class="relative">
          <Search
            class="pointer-events-none absolute top-1/2 left-3 size-3.5 -translate-y-1/2 text-muted-foreground"
          />
          <input
            v-model="searchKeyword"
            type="search"
            placeholder="筛选控件名称或字段…"
            aria-label="筛选控件"
            class="h-9 w-full rounded-full border border-input bg-muted/60 pr-3 pl-9 text-[13px] tracking-[-0.01em] text-foreground transition-colors duration-150 placeholder:text-muted-foreground focus-visible:bg-card focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring max-[1100px]:h-11 max-[1100px]:text-base"
          />
        </div>
      </div>

      <TabsContent value="project" class="flex min-h-0 flex-1 flex-col">
        <div class="shrink-0 space-y-2.5 border-y border-foreground/[0.06] px-4 py-3">
          <div class="flex items-center justify-between gap-2">
            <span :class="SECTION_TITLE_CLASS"> 项目文件夹 ({{ folders.length }}) </span>
            <div class="flex items-center gap-1">
              <button
                type="button"
                class="inline-flex items-center gap-1 rounded-full px-2 py-1 text-[12px] font-medium tracking-[-0.01em] text-primary transition-colors duration-150 hover:bg-primary/[0.07] focus-visible:outline-2 focus-visible:outline-ring"
                @click="emit('create-folder')"
              >
                <Plus class="size-3" />
                新建
              </button>
              <button
                type="button"
                class="inline-flex items-center gap-1 rounded-full px-2 py-1 text-[12px] font-medium tracking-[-0.01em] text-muted-foreground transition-colors duration-150 hover:bg-destructive/[0.07] hover:text-destructive focus-visible:outline-2 focus-visible:outline-ring"
                title="清空浏览器 IndexedDB 中保存的所有文件夹与控件"
                aria-label="清空数据库"
                @click="emit('clear-database')"
              >
                <Trash2 class="size-3" />
                清空数据库
              </button>
            </div>
          </div>
          <p v-if="folders.length" class="text-[12px] leading-relaxed text-muted-foreground">
            旧版导入的控件可能含有已填答案。复用前请检查默认值，必要时删除旧控件再重新导入。
          </p>
          <div class="max-h-40 space-y-0.5 overflow-y-auto pr-0.5">
            <div
              v-for="folder in folders"
              :key="folder.id"
              :class="[
                'group flex items-center justify-between gap-1 rounded-md px-2.5 py-2 text-[13px] transition-colors duration-150',
                activeFolderId === folder.id
                  ? 'bg-primary/[0.08] font-medium text-primary'
                  : 'text-foreground hover:bg-muted',
              ]"
            >
              <button
                type="button"
                class="flex min-w-0 flex-1 items-center justify-between gap-2 text-left"
                @click="emit('select-folder', folder.id)"
              >
                <span class="truncate">{{ folder.name }}</span>
                <span class="shrink-0 text-[12px] tabular-nums opacity-60">
                  {{ folderCounts[folder.id] ?? 0 }}
                </span>
              </button>
              <div
                class="flex shrink-0 items-center gap-0.5 opacity-0 pointer-coarse:opacity-100 group-hover:opacity-100 focus-within:opacity-100"
              >
                <button
                  type="button"
                  class="flex size-7 items-center justify-center rounded-full text-muted-foreground transition-colors duration-150 hover:bg-foreground/[0.06] hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring"
                  title="重命名文件夹"
                  aria-label="重命名文件夹"
                  @click="emit('rename-folder', folder)"
                >
                  <Pencil class="size-3.5" />
                </button>
                <button
                  v-if="folders.length > 1"
                  type="button"
                  class="flex size-7 items-center justify-center rounded-full text-muted-foreground transition-colors duration-150 hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-ring"
                  title="删除文件夹"
                  aria-label="删除文件夹"
                  @click="emit('delete-folder', folder)"
                >
                  <Trash2 class="size-3.5" />
                </button>
              </div>
            </div>
          </div>
        </div>

        <Tabs v-model="controlTab" class="flex min-h-0 flex-1 flex-col">
          <div class="shrink-0 px-4 pt-3">
            <TabsList aria-label="项目控件分类">
              <TabsTrigger
                v-for="mode in SPLIT_MODES"
                :key="mode.value"
                :value="mode.value"
                class="px-1.5"
              >
                {{ mode.label }}
                <span class="text-xs tabular-nums text-muted-foreground">{{
                  controlsByMode[mode.value].length
                }}</span>
              </TabsTrigger>
            </TabsList>
          </div>
          <TabsContent
            v-for="mode in SPLIT_MODES"
            :key="mode.value"
            :value="mode.value"
            class="flex min-h-0 flex-1 flex-col"
          >
            <div
              v-if="controlsByMode[mode.value].length"
              class="flex shrink-0 items-center justify-between gap-2 border-b border-foreground/[0.06] px-4 py-2"
            >
              <span class="text-[12px] tabular-nums text-muted-foreground">
                共 {{ controlsByMode[mode.value].length }} 个控件
              </span>
              <button
                type="button"
                class="inline-flex items-center gap-1 rounded-full px-2 py-1 text-[12px] font-medium tracking-[-0.01em] text-primary transition-colors duration-150 hover:bg-primary/[0.07] focus-visible:outline-2 focus-visible:outline-ring"
                @click="emit('apply-all')"
              >
                <LayoutGrid class="size-3" />
                全部铺入画布
              </button>
            </div>

            <div class="min-h-0 flex-1 space-y-2 overflow-y-auto p-4">
              <div
                v-if="controlsByMode[mode.value].length === 0"
                class="flex flex-col items-center justify-center gap-2.5 rounded-lg border border-dashed border-border bg-muted/40 px-4 py-9 text-center"
              >
                <div
                  class="flex size-11 items-center justify-center rounded-full bg-muted text-muted-foreground"
                >
                  <FileUp class="size-5" />
                </div>
                <p class="text-[14px] font-semibold tracking-[-0.01em] text-foreground">
                  {{ searchKeyword.trim() ? "没有匹配的控件" : "暂无" + mode.label + "控件" }}
                </p>
                <p class="max-w-[15rem] text-[12px] leading-relaxed text-muted-foreground">
                  {{
                    searchKeyword.trim()
                      ? "试试其他关键词，或切换分类查看。"
                      : "导入 PDF 模板后，智能字段和表格框线会分别显示在两个标签页中。"
                  }}
                </p>
                <Button
                  v-if="!searchKeyword.trim()"
                  type="button"
                  variant="secondary-pill"
                  size="xs"
                  @click="emit('import-template')"
                >
                  导入 PDF 模板
                </Button>
              </div>

              <div
                v-for="ctrl in controlsByMode[mode.value]"
                :key="ctrl.id"
                draggable="true"
                class="group rounded-lg border border-border bg-card p-3 transition-[border-color,background-color,box-shadow] duration-150 hover:border-foreground/20 hover:shadow-[0_1px_2px_rgb(0_0_0/0.04)]"
                @dragstart="handleDragStart($event, 'saved', ctrl.id)"
              >
                <div class="flex items-start justify-between gap-2">
                  <div class="min-w-0 flex-1 space-y-1">
                    <div class="flex items-center gap-1.5">
                      <ControlKindBadge :kind="ctrl.kind" />
                      <span
                        class="truncate text-[13px] font-medium tracking-[-0.01em] text-foreground"
                      >
                        {{ ctrl.label }}
                      </span>
                    </div>
                    <p class="truncate font-mono text-[11px] text-muted-foreground">
                      {{ ctrl.name }} · {{ Math.round(ctrl.width) }}×{{ Math.round(ctrl.height) }}
                      pt
                    </p>
                    <p
                      v-if="ctrl.sourceTemplate"
                      class="truncate text-[11px] text-muted-foreground"
                    >
                      来源：{{ ctrl.sourceTemplate }}
                    </p>
                  </div>
                  <div class="flex shrink-0 items-center gap-1">
                    <Button
                      type="button"
                      variant="secondary-pill"
                      size="xs"
                      title="添加到当前画布"
                      @click="emit('add-saved', ctrl)"
                    >
                      <Plus class="size-3" />
                      添加
                    </Button>
                    <button
                      type="button"
                      class="flex size-7 items-center justify-center rounded-full text-muted-foreground opacity-0 transition-colors duration-150 pointer-coarse:opacity-100 group-hover:opacity-100 hover:bg-destructive/10 hover:text-destructive focus:opacity-100 focus-visible:outline-2 focus-visible:outline-ring"
                      title="从文件夹移除"
                      aria-label="从文件夹移除控件"
                      @click="emit('remove-saved', ctrl)"
                    >
                      <Trash2 class="size-3.5" />
                    </button>
                  </div>
                </div>
              </div>
            </div>
          </TabsContent>
        </Tabs>
      </TabsContent>

      <TabsContent value="preset" class="min-h-0 flex-1 space-y-2 overflow-y-auto p-4">
        <p class="px-0.5 pb-0.5 text-[12px] leading-relaxed text-muted-foreground">
          点击「添加」将控件放到画布上，再拖动调整位置。
        </p>
        <div
          v-for="preset in filteredPresets"
          :key="preset.key"
          draggable="true"
          class="group rounded-lg border border-border bg-card p-3 transition-[border-color,background-color,box-shadow] duration-150 hover:border-foreground/20 hover:shadow-[0_1px_2px_rgb(0_0_0/0.04)]"
          @dragstart="handleDragStart($event, 'preset', preset.key)"
        >
          <div class="flex items-start justify-between gap-2.5">
            <div class="min-w-0 flex-1 space-y-1">
              <div class="flex items-center gap-1.5">
                <ControlKindBadge :kind="preset.kind" />
                <span class="truncate text-[13px] font-medium tracking-[-0.01em] text-foreground">
                  {{ preset.title }}
                </span>
              </div>
              <p class="text-[12px] leading-relaxed text-muted-foreground">
                {{ preset.description }}
              </p>
            </div>
            <div class="flex shrink-0 flex-col items-end gap-1.5">
              <Button
                type="button"
                variant="secondary-pill"
                size="xs"
                @click="emit('add-preset', preset)"
              >
                <Plus class="size-3" />
                添加
              </Button>
              <button
                type="button"
                class="rounded-full px-1.5 py-0.5 text-[11px] font-medium text-primary transition-colors duration-150 hover:bg-primary/[0.07] focus-visible:outline-2 focus-visible:outline-ring"
                @click="emit('save-preset', preset)"
              >
                存入项目库
              </button>
            </div>
          </div>
        </div>
      </TabsContent>
    </Tabs>
  </aside>
</template>
