<script setup lang="ts">
import {
  ChevronRight,
  FileUp,
  FolderOpen,
  LayoutGrid,
  Pencil,
  Plus,
  Search,
  Sparkles,
  Trash2,
  X,
} from "@lucide/vue";
import { ref } from "vue";
import { Button } from "@/components/ui/button";
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from "@/components/ui/collapsible";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { CONTROL_DRAG_MIME } from "../controlFactory";
import { SECTION_TITLE_CLASS, SPLIT_MODES } from "../composerUi";
import type { PresetControlDefinition } from "../presets";
import type { ParseMode, ProjectFolder, SavedControl } from "../types";
import ControlKindBadge from "./ControlKindBadge.vue";

const libraryTab = defineModel<string>("libraryTab", { required: true });
const controlTab = defineModel<ParseMode>("controlTab", { required: true });
const searchKeyword = defineModel<string>("searchKeyword", { required: true });
const foldersOpen = ref(true);

defineProps<{
  folders: readonly ProjectFolder[];
  folderCounts: Record<string, number>;
  activeFolder?: ProjectFolder;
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
    class="flex min-h-0 w-[18.5rem] shrink-0 flex-col border-r border-border bg-card max-[1100px]:w-full max-[1100px]:border-r-0 max-[1100px]:overflow-y-auto max-[1100px]:[&_button]:min-h-10 max-[1100px]:[&_button]:min-w-10"
  >
    <Tabs v-model="libraryTab" class="flex min-h-0 flex-1 flex-col max-[1100px]:min-h-[32rem]">
      <div class="shrink-0 space-y-2 border-b border-foreground/[0.06] px-3 py-2.5">
        <TabsList aria-label="控件来源" class="w-full">
          <TabsTrigger value="project" class="flex-1 gap-1.5 px-1.5 text-[12px]">
            <FolderOpen class="size-3.5" />
            项目控件库
          </TabsTrigger>
          <TabsTrigger value="preset" class="flex-1 gap-1.5 px-1.5 text-[12px]">
            <Sparkles class="size-3.5" />
            预设控件
          </TabsTrigger>
        </TabsList>

        <div class="relative flex items-center">
          <Search
            class="pointer-events-none absolute left-2.5 size-3.5 text-muted-foreground"
            aria-hidden="true"
          />
          <input
            v-model="searchKeyword"
            type="text"
            placeholder="筛选控件名称或字段…"
            aria-label="筛选控件"
            class="h-8 w-full rounded-full border border-foreground/[0.1] bg-background pl-8 text-[12px] tracking-[-0.01em] text-foreground transition-colors duration-150 placeholder:text-muted-foreground focus-visible:border-ring focus-visible:bg-card focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring max-[1100px]:h-11 max-[1100px]:text-base"
            :class="searchKeyword ? 'pr-7' : 'pr-3'"
          />
          <button
            v-if="searchKeyword"
            type="button"
            aria-label="清空筛选"
            class="absolute right-1.5 inline-flex size-5 items-center justify-center rounded-full text-muted-foreground transition-colors hover:bg-foreground/[0.06] hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring"
            @click="searchKeyword = ''"
          >
            <X class="size-3.5" />
          </button>
        </div>
      </div>

      <TabsContent value="project" class="flex min-h-0 flex-1 flex-col">
        <div class="shrink-0 px-3 pt-2.5">
          <Collapsible
            v-model:open="foldersOpen"
            class="rounded-md border border-foreground/[0.08] bg-background p-2.5"
          >
            <div class="flex items-center justify-between gap-1.5">
              <CollapsibleTrigger
                type="button"
                class="flex min-h-6 min-w-0 flex-1 items-center gap-1 rounded-sm text-left text-muted-foreground hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring"
                :title="foldersOpen ? '收起项目文件夹' : '展开项目文件夹'"
              >
                <ChevronRight
                  aria-hidden="true"
                  class="size-3.5 shrink-0 motion-safe:transition-transform"
                  :class="{ 'rotate-90': foldersOpen }"
                />
                <span :class="[SECTION_TITLE_CLASS, 'shrink-0']">
                  项目文件夹 ({{ folders.length }})
                </span>
                <span
                  v-if="!foldersOpen && activeFolder"
                  class="ml-auto truncate pl-1 text-[12px] font-medium text-primary"
                  :title="activeFolder.name"
                >
                  {{ activeFolder.name }}
                </span>
              </CollapsibleTrigger>
              <div v-if="foldersOpen" class="flex shrink-0 items-center gap-0.5">
                <Button
                  type="button"
                  variant="ghost"
                  size="xs"
                  class="min-h-6 px-1.5 text-[11px] text-primary hover:bg-primary/[0.07] hover:text-primary"
                  @click="emit('create-folder')"
                >
                  <Plus class="size-3" />
                  新建
                </Button>
                <Button
                  type="button"
                  variant="ghost"
                  size="xs"
                  class="min-h-6 px-1.5 text-[11px] text-muted-foreground hover:bg-destructive/[0.07] hover:text-destructive"
                  title="清空浏览器 IndexedDB 中保存的所有文件夹与控件"
                  aria-label="清空数据库"
                  @click="emit('clear-database')"
                >
                  <Trash2 class="size-3" />
                  清空
                </Button>
              </div>
            </div>
            <CollapsibleContent class="space-y-2">
              <p v-if="folders.length" class="pt-2 text-[11px] leading-snug text-muted-foreground">
                旧版导入控件可能含已填值，复用前请检查默认值。
              </p>
              <div
                class="max-h-36 space-y-0.5 overflow-y-auto overscroll-contain pr-0.5 [scrollbar-gutter:stable]"
              >
                <div
                  v-for="folder in folders"
                  :key="folder.id"
                  :class="[
                    'group flex items-center justify-between gap-1 rounded-sm px-2 py-1 text-[12px] transition-colors duration-150',
                    activeFolder?.id === folder.id
                      ? 'bg-primary/[0.09] font-medium text-primary'
                      : 'text-foreground hover:bg-card',
                  ]"
                >
                  <button
                    type="button"
                    class="flex min-w-0 flex-1 items-center justify-between gap-2 text-left focus-visible:outline-2 focus-visible:outline-ring"
                    @click="emit('select-folder', folder.id)"
                  >
                    <span class="truncate">{{ folder.name }}</span>
                    <span class="shrink-0 font-mono text-[10px] tabular-nums opacity-65">
                      {{ folderCounts[folder.id] ?? 0 }}
                    </span>
                  </button>
                  <div
                    class="flex shrink-0 items-center gap-0.5 opacity-0 pointer-coarse:opacity-100 group-hover:opacity-100 focus-within:opacity-100"
                  >
                    <button
                      type="button"
                      class="flex size-6 items-center justify-center rounded-[6px] text-muted-foreground transition-colors duration-150 hover:bg-foreground/[0.06] hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring"
                      title="重命名文件夹"
                      aria-label="重命名文件夹"
                      @click="emit('rename-folder', folder)"
                    >
                      <Pencil class="size-3" />
                    </button>
                    <button
                      v-if="folders.length > 1"
                      type="button"
                      class="flex size-6 items-center justify-center rounded-[6px] text-muted-foreground transition-colors duration-150 hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-ring"
                      title="删除文件夹"
                      aria-label="删除文件夹"
                      @click="emit('delete-folder', folder)"
                    >
                      <Trash2 class="size-3" />
                    </button>
                  </div>
                </div>
              </div>
            </CollapsibleContent>
          </Collapsible>
        </div>

        <Tabs v-model="controlTab" class="flex min-h-0 flex-1 flex-col">
          <div class="shrink-0 px-3 pt-2.5">
            <TabsList aria-label="项目控件分类">
              <TabsTrigger
                v-for="mode in SPLIT_MODES"
                :key="mode.value"
                :value="mode.value"
                class="gap-1 px-1.5 text-[12px]"
              >
                {{ mode.label }}
                <span
                  class="rounded-full bg-foreground/[0.08] px-1 text-[10px] font-semibold tabular-nums leading-4 text-foreground/80"
                >
                  {{ controlsByMode[mode.value].length }}
                </span>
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
              class="flex shrink-0 items-center justify-between gap-2 border-b border-foreground/[0.06] px-3 py-1.5"
            >
              <span class="text-[11px] tabular-nums text-muted-foreground">
                共 {{ controlsByMode[mode.value].length }} 个控件
              </span>
              <Button
                type="button"
                variant="ghost"
                size="xs"
                class="min-h-6 px-1.5 text-[11px] text-primary hover:bg-primary/[0.07] hover:text-primary"
                @click="emit('apply-all')"
              >
                <LayoutGrid class="size-3" />
                全部铺入画布
              </Button>
            </div>

            <div
              class="min-h-0 flex-1 space-y-1.5 overflow-y-auto overscroll-contain p-2.5 [scrollbar-gutter:stable]"
            >
              <div
                v-if="controlsByMode[mode.value].length === 0"
                class="flex flex-col items-center justify-center gap-2 rounded-md border border-dashed border-input bg-background/70 px-3 py-6 text-center"
              >
                <div
                  class="flex size-9 items-center justify-center rounded-full bg-muted text-muted-foreground"
                >
                  <FileUp class="size-4" />
                </div>
                <p class="text-[12px] font-semibold tracking-[-0.01em] text-foreground">
                  {{ searchKeyword.trim() ? "没有匹配的控件" : "暂无" + mode.label + "控件" }}
                </p>
                <p class="max-w-[14rem] text-[11px] leading-relaxed text-muted-foreground">
                  {{
                    searchKeyword.trim()
                      ? "试试其他关键词，或切换分类查看。"
                      : "导入 PDF 模板后，智能字段和表格框线会分别显示在两个标签页中。"
                  }}
                </p>
                <Button
                  v-if="!searchKeyword.trim()"
                  type="button"
                  variant="outline"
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
                class="group rounded-sm border border-foreground/[0.08] bg-card px-2.5 py-2 transition-colors duration-150 hover:bg-background"
                @dragstart="handleDragStart($event, 'saved', ctrl.id)"
              >
                <div class="flex items-start justify-between gap-1.5">
                  <div class="min-w-0 flex-1 space-y-1">
                    <div class="flex items-center gap-1.5">
                      <ControlKindBadge :kind="ctrl.kind" />
                      <span
                        class="truncate text-[12px] font-medium tracking-[-0.01em] text-foreground"
                        :title="ctrl.label"
                      >
                        {{ ctrl.label }}
                      </span>
                    </div>
                    <p class="truncate font-mono text-[10px] tabular-nums text-muted-foreground">
                      {{ ctrl.name }} · {{ Math.round(ctrl.width) }}×{{ Math.round(ctrl.height) }}pt
                    </p>
                    <p
                      v-if="ctrl.sourceTemplate"
                      class="truncate text-[10px] text-muted-foreground"
                      :title="ctrl.sourceTemplate"
                    >
                      来源：{{ ctrl.sourceTemplate }}
                    </p>
                  </div>
                  <div class="flex shrink-0 items-center gap-1">
                    <Button
                      type="button"
                      variant="outline"
                      size="xs"
                      class="min-h-6 rounded-sm px-2 text-[11px]"
                      title="添加到当前画布"
                      @click="emit('add-saved', ctrl)"
                    >
                      <Plus class="size-3" />
                      添加
                    </Button>
                    <button
                      type="button"
                      class="flex size-6 items-center justify-center rounded-[6px] text-muted-foreground opacity-0 transition-colors duration-150 pointer-coarse:opacity-100 group-hover:opacity-100 hover:bg-destructive/10 hover:text-destructive focus:opacity-100 focus-visible:outline-2 focus-visible:outline-ring"
                      title="从文件夹移除"
                      aria-label="从文件夹移除控件"
                      @click="emit('remove-saved', ctrl)"
                    >
                      <Trash2 class="size-3" />
                    </button>
                  </div>
                </div>
              </div>
            </div>
          </TabsContent>
        </Tabs>
      </TabsContent>

      <TabsContent
        value="preset"
        class="min-h-0 flex-1 space-y-1.5 overflow-y-auto overscroll-contain p-2.5 [scrollbar-gutter:stable]"
      >
        <p class="px-0.5 pb-0.5 text-[11px] leading-snug text-muted-foreground">
          点击「添加」或拖到画布上即可放置，支持再微调位置与属性。
        </p>
        <div
          v-for="preset in filteredPresets"
          :key="preset.key"
          draggable="true"
          class="group rounded-sm border border-foreground/[0.08] bg-card px-2.5 py-2 transition-colors duration-150 hover:bg-background"
          @dragstart="handleDragStart($event, 'preset', preset.key)"
        >
          <div class="flex items-start justify-between gap-2">
            <div class="min-w-0 flex-1 space-y-0.5">
              <div class="flex items-center gap-1.5">
                <ControlKindBadge :kind="preset.kind" />
                <span class="truncate text-[12px] font-medium tracking-[-0.01em] text-foreground">
                  {{ preset.title }}
                </span>
              </div>
              <p class="text-[11px] leading-snug text-muted-foreground">
                {{ preset.description }}
              </p>
            </div>
            <div class="flex shrink-0 flex-col items-end gap-1">
              <Button
                type="button"
                variant="outline"
                size="xs"
                class="min-h-6 rounded-sm px-2 text-[11px]"
                @click="emit('add-preset', preset)"
              >
                <Plus class="size-3" />
                添加
              </Button>
              <button
                type="button"
                class="rounded-[6px] px-1.5 py-0.5 text-[10px] font-medium text-primary transition-colors duration-150 hover:bg-primary/[0.07] focus-visible:outline-2 focus-visible:outline-ring"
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
