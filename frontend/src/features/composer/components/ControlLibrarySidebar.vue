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
import type { PresetControlDefinition } from "../presets";
import type { ProjectFolder, SavedControl } from "../types";
import ControlKindBadge from "./ControlKindBadge.vue";

const libraryTab = defineModel<string>("libraryTab", { required: true });
const searchKeyword = defineModel<string>("searchKeyword", { required: true });

defineProps<{
  folders: readonly ProjectFolder[];
  folderCounts: Record<string, number>;
  activeFolderId: string;
  folderControls: readonly SavedControl[];
  filteredFolderControls: readonly SavedControl[];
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
    class="flex min-h-0 w-[19.5rem] shrink-0 flex-col border-r border-border bg-card max-[1100px]:w-full max-[1100px]:border-r-0 max-[1100px]:overflow-y-auto max-[1100px]:[&_button]:min-h-10 max-[1100px]:[&_button]:min-w-10"
  >
    <Tabs v-model="libraryTab" class="flex min-h-0 flex-1 flex-col max-[1100px]:min-h-[32rem]">
      <div class="shrink-0 border-b border-foreground/[0.06] px-3.5 pt-3 pb-2.5 space-y-2.5">
        <TabsList aria-label="控件来源" class="w-full">
          <TabsTrigger value="project" class="flex-1 gap-1 text-[12px]">
            <FolderOpen class="size-3.5" />
            项目控件库
          </TabsTrigger>
          <TabsTrigger value="preset" class="flex-1 gap-1 text-[12px]">
            <Sparkles class="size-3.5" />
            预设控件
          </TabsTrigger>
        </TabsList>

        <div class="relative">
          <Search
            class="pointer-events-none absolute top-1/2 -translate-y-1/2 left-2.5 size-3.5 text-muted-foreground"
          />
          <input
            v-model="searchKeyword"
            type="search"
            placeholder="筛选控件名称或字段…"
            aria-label="筛选控件"
            class="h-7.5 w-full rounded-sm border border-input bg-background pr-2.5 pl-8 text-[12px] max-[1100px]:h-11 max-[1100px]:text-base focus-visible:outline-2 focus-visible:outline-ring"
          />
        </div>
      </div>

      <TabsContent value="project" class="flex min-h-0 flex-1 flex-col">
        <div class="shrink-0 border-b border-foreground/[0.06] bg-secondary/50 p-3 space-y-2">
          <div class="flex items-center justify-between">
            <span class="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
              项目文件夹 ({{ folders.length }})
            </span>
            <div class="flex items-center gap-2">
              <button
                type="button"
                class="inline-flex items-center gap-1 text-[11px] font-medium text-primary hover:underline"
                @click="emit('create-folder')"
              >
                <Plus class="size-3" />
                新建
              </button>
              <span class="h-3 w-px bg-border" aria-hidden="true" />
              <button
                type="button"
                class="inline-flex items-center gap-1 text-[11px] font-medium text-destructive/80 hover:text-destructive hover:underline"
                title="清空浏览器 IndexedDB 中保存的所有文件夹与控件"
                aria-label="清空数据库"
                @click="emit('clear-database')"
              >
                <Trash2 class="size-3" />
                清空数据库
              </button>
            </div>
          </div>
          <p v-if="folders.length" class="text-muted-foreground text-xs leading-relaxed">
            旧版导入的控件可能含有已填答案。复用前请检查默认值，必要时删除旧控件再重新导入。
          </p>
          <div class="max-h-36 space-y-1 overflow-y-auto pr-0.5">
            <div
              v-for="folder in folders"
              :key="folder.id"
              :class="[
                'group flex items-center justify-between gap-1 rounded-sm border px-2.5 py-1.5 text-[12px]',
                activeFolderId === folder.id
                  ? 'border-primary/40 bg-primary/[0.07] text-primary font-medium'
                  : 'border-transparent bg-card hover:border-border text-foreground',
              ]"
            >
              <button
                type="button"
                class="flex min-w-0 flex-1 items-center justify-between gap-2 text-left"
                @click="emit('select-folder', folder.id)"
              >
                <span class="truncate">{{ folder.name }}</span>
                <span class="shrink-0 text-[11px] tabular-nums text-muted-foreground">
                  {{ folderCounts[folder.id] ?? 0 }}
                </span>
              </button>
              <div
                class="flex shrink-0 items-center gap-0.5 opacity-0 pointer-coarse:opacity-100 group-hover:opacity-100 focus-within:opacity-100"
              >
                <button
                  type="button"
                  class="flex size-5 items-center justify-center rounded hover:bg-foreground/[0.06]"
                  title="重命名文件夹"
                  aria-label="重命名文件夹"
                  @click="emit('rename-folder', folder)"
                >
                  <Pencil class="size-3" />
                </button>
                <button
                  v-if="folders.length > 1"
                  type="button"
                  class="flex size-5 items-center justify-center rounded text-destructive hover:bg-destructive/10"
                  title="删除文件夹"
                  aria-label="删除文件夹"
                  @click="emit('delete-folder', folder)"
                >
                  <Trash2 class="size-3" />
                </button>
              </div>
            </div>
          </div>
        </div>

        <div class="flex min-h-0 flex-1 flex-col">
          <div
            v-if="folderControls.length > 0"
            class="flex shrink-0 items-center justify-between border-b border-foreground/[0.05] px-3.5 py-2"
          >
            <span class="text-[11px] text-muted-foreground tabular-nums">
              共 {{ filteredFolderControls.length }} 个控件
            </span>
            <button
              type="button"
              class="inline-flex items-center gap-1 text-[11px] font-medium text-primary hover:underline"
              @click="emit('apply-all')"
            >
              <LayoutGrid class="size-3" />
              全部铺入画布
            </button>
          </div>

          <div class="min-h-0 flex-1 overflow-y-auto p-3 space-y-2">
            <div
              v-if="filteredFolderControls.length === 0"
              class="flex flex-col items-center justify-center gap-2 rounded-lg border border-dashed border-border bg-secondary/40 px-4 py-8 text-center"
            >
              <FileUp class="size-5 text-muted-foreground" />
              <p class="text-[12px] font-medium text-foreground">
                {{ folderControls.length === 0 ? "当前文件夹暂无控件" : "没有匹配的控件" }}
              </p>
              <p class="text-[11px] leading-relaxed text-muted-foreground">
                点击右上角「导入模板」或直接拖入任意 PDF（AcroForm / XFA / 表格 /
                扫描件），拆分后的控件将保存至此。
              </p>
              <Button
                v-if="folderControls.length === 0"
                type="button"
                variant="outline"
                size="xs"
                @click="emit('import-template')"
              >
                导入 PDF 模板
              </Button>
            </div>

            <div
              v-for="ctrl in filteredFolderControls"
              :key="ctrl.id"
              draggable="true"
              class="group rounded-md border border-border bg-background/70 p-2.5 hover:border-primary/40 hover:bg-card"
              @dragstart="handleDragStart($event, 'saved', ctrl.id)"
            >
              <div class="flex items-start justify-between gap-2">
                <div class="min-w-0 flex-1">
                  <div class="flex items-center gap-1.5">
                    <ControlKindBadge :kind="ctrl.kind" />
                    <span class="truncate text-[12px] font-medium text-foreground">
                      {{ ctrl.label }}
                    </span>
                  </div>
                  <p class="mt-1 truncate font-mono text-[10px] text-muted-foreground">
                    {{ ctrl.name }} · {{ Math.round(ctrl.width) }}×{{ Math.round(ctrl.height) }} pt
                  </p>
                  <p v-if="ctrl.sourceTemplate" class="truncate text-[10px] text-muted-foreground">
                    来源: {{ ctrl.sourceTemplate }}
                  </p>
                </div>
                <div class="flex shrink-0 items-center gap-1">
                  <Button
                    type="button"
                    variant="secondary"
                    size="xs"
                    title="添加到当前画布"
                    @click="emit('add-saved', ctrl)"
                  >
                    <Plus class="size-3" />
                    添加
                  </Button>
                  <button
                    type="button"
                    class="flex size-6 items-center justify-center rounded text-muted-foreground opacity-0 pointer-coarse:opacity-100 group-hover:opacity-100 hover:bg-destructive/10 hover:text-destructive focus:opacity-100"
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
        </div>
      </TabsContent>

      <TabsContent value="preset" class="min-h-0 flex-1 overflow-y-auto p-3 space-y-2">
        <p class="px-0.5 text-[11px] text-muted-foreground">
          点击「添加」将控件放到画布上，再拖动调整位置。
        </p>
        <div
          v-for="preset in filteredPresets"
          :key="preset.key"
          draggable="true"
          class="rounded-md border border-border bg-background/70 p-2.5 hover:border-primary/40 hover:bg-card"
          @dragstart="handleDragStart($event, 'preset', preset.key)"
        >
          <div class="flex items-start justify-between gap-2">
            <div class="min-w-0 flex-1 space-y-1">
              <div class="flex items-center gap-1.5">
                <ControlKindBadge :kind="preset.kind" />
                <span class="truncate text-[12px] font-medium text-foreground">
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
                variant="secondary"
                size="xs"
                @click="emit('add-preset', preset)"
              >
                <Plus class="size-3" />
                添加
              </Button>
              <button
                type="button"
                class="text-[10px] text-primary hover:underline"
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
