<script setup lang="ts">
import {
  ArrowLeft,
  ChevronLeft,
  ChevronRight,
  Download,
  Eye,
  EyeOff,
  FilePlus2,
  FileUp,
  FolderPlus,
  Grid,
  RotateCw,
  Trash2,
} from "@lucide/vue";
import { RouterLink } from "vue-router";
import AppTopBar from "@/components/shared/AppTopBar.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { PAGE_PRESETS } from "../presets";

const exportFilename = defineModel<string>("exportFilename", { required: true });
const zoom = defineModel<number>("zoom", { required: true });

defineProps<{
  currentPagePresetId: string;
  currentPageIndex: number;
  pageCount: number;
  snapToGrid: boolean;
  hasAnyBackground: boolean;
  showBackground: boolean;
  busyParsing: boolean;
  busyExporting: boolean;
  totalCanvasControls: number;
}>();

const emit = defineEmits<{
  "change-preset": [presetId: string];
  "toggle-orientation": [];
  "prev-page": [];
  "next-page": [];
  "add-page": [];
  "remove-page": [];
  "toggle-snap": [];
  "toggle-background": [];
  "clear-backgrounds": [];
  "create-folder": [];
  "import-template": [];
  "clear-canvas": [];
  "export-pdf": [];
}>();
</script>

<template>
  <AppTopBar>
    <template #left>
      <RouterLink
        :to="{ name: 'workbench' }"
        class="inline-flex h-8 shrink-0 items-center gap-1 rounded-sm border border-input bg-card px-2.5 text-[12px] font-medium text-foreground hover:bg-muted"
      >
        <ArrowLeft class="size-3.5" />
        返回工作台
      </RouterLink>
      <div class="flex min-w-0 shrink items-center gap-2">
        <h1 class="min-w-0 truncate text-[16px] font-semibold tracking-[-0.018em] text-foreground">
          表单控件拼装器
        </h1>
        <StatusBadge class="hidden shrink-0 2xl:inline-flex" tone="ok"
          >IndexedDB 复用库</StatusBadge
        >
      </div>
      <input
        v-model="exportFilename"
        type="text"
        aria-label="导出 PDF 文件名"
        class="h-8 w-40 shrink-0 rounded-sm border border-input bg-card px-2.5 text-[12px] text-foreground focus-visible:outline-2 focus-visible:outline-ring"
      />
    </template>

    <template #right>
      <div class="flex items-center gap-1 rounded-sm border border-input bg-card px-1.5 py-0.5">
        <select
          :value="currentPagePresetId"
          aria-label="纸张规格"
          class="h-7 bg-transparent text-[12px] text-foreground outline-none"
          @change="emit('change-preset', ($event.target as HTMLSelectElement).value)"
        >
          <option v-for="preset in PAGE_PRESETS" :key="preset.id" :value="preset.id">
            {{ preset.id }}
          </option>
          <option v-if="currentPagePresetId === 'CUSTOM'" value="CUSTOM">自定义</option>
        </select>
        <button
          type="button"
          class="flex size-7 items-center justify-center rounded-xs text-muted-foreground hover:bg-accent hover:text-foreground"
          title="切换横/纵向"
          aria-label="切换页面方向"
          @click="emit('toggle-orientation')"
        >
          <RotateCw class="size-3.5" />
        </button>
        <span class="mx-0.5 h-4 w-px bg-border" aria-hidden="true" />
        <button
          type="button"
          class="flex size-7 items-center justify-center rounded-xs text-muted-foreground hover:bg-accent disabled:opacity-35"
          :disabled="currentPageIndex === 0"
          aria-label="上一页"
          @click="emit('prev-page')"
        >
          <ChevronLeft class="size-3.5" />
        </button>
        <span class="px-1 text-[12px] tabular-nums text-foreground">
          {{ currentPageIndex + 1 }} / {{ pageCount }}
        </span>
        <button
          type="button"
          class="flex size-7 items-center justify-center rounded-xs text-muted-foreground hover:bg-accent disabled:opacity-35"
          :disabled="currentPageIndex >= pageCount - 1"
          aria-label="下一页"
          @click="emit('next-page')"
        >
          <ChevronRight class="size-3.5" />
        </button>
        <button
          type="button"
          class="flex size-7 items-center justify-center rounded-xs text-primary hover:bg-primary/10"
          title="新增一页"
          aria-label="新增一页"
          @click="emit('add-page')"
        >
          <FilePlus2 class="size-3.5" />
        </button>
        <button
          v-if="pageCount > 1"
          type="button"
          class="flex size-7 items-center justify-center rounded-xs text-destructive hover:bg-destructive/10"
          title="删除当前页"
          aria-label="删除当前页"
          @click="emit('remove-page')"
        >
          <Trash2 class="size-3.5" />
        </button>
      </div>

      <div class="flex items-center gap-1 rounded-sm border border-input bg-card px-1.5 py-0.5">
        <select
          v-model.number="zoom"
          aria-label="画布缩放比例"
          class="h-7 bg-transparent text-[12px] tabular-nums text-foreground outline-none"
        >
          <option :value="0.75">75%</option>
          <option :value="1">100%</option>
          <option :value="1.25">125%</option>
        </select>
        <button
          type="button"
          :class="[
            'flex h-7 items-center gap-1 rounded-xs px-2 text-[12px]',
            snapToGrid
              ? 'bg-primary/10 text-primary font-medium'
              : 'text-muted-foreground hover:bg-accent',
          ]"
          title="8pt 网格对齐"
          @click="emit('toggle-snap')"
        >
          <Grid class="size-3.5" />
          网格
        </button>
      </div>

      <div
        v-if="hasAnyBackground"
        class="flex items-center gap-1 rounded-sm border border-input bg-card px-1.5 py-0.5"
      >
        <button
          type="button"
          class="flex h-7 items-center gap-1 rounded-xs px-2 text-[12px] text-foreground hover:bg-accent"
          @click="emit('toggle-background')"
        >
          <Eye v-if="showBackground" class="size-3.5 text-primary" />
          <EyeOff v-else class="size-3.5 text-muted-foreground" />
          {{ showBackground ? "隐藏底图" : "显示底图" }}
        </button>
        <button
          type="button"
          class="flex size-7 items-center justify-center rounded-xs text-muted-foreground hover:bg-destructive/10 hover:text-destructive"
          title="移除参考底图"
          aria-label="移除参考底图"
          @click="emit('clear-backgrounds')"
        >
          <Trash2 class="size-3.5" />
        </button>
      </div>

      <Button type="button" variant="outline" size="sm" @click="emit('create-folder')">
        <FolderPlus class="size-3.5" />
        新建项目文件夹
      </Button>

      <Button
        type="button"
        variant="secondary"
        size="sm"
        :disabled="busyParsing || busyExporting"
        @click="emit('import-template')"
      >
        <FileUp class="size-3.5" />
        {{ busyParsing ? "正在拆分…" : "导入模板" }}
      </Button>

      <Button
        type="button"
        variant="ghost"
        size="sm"
        :disabled="(totalCanvasControls === 0 && !hasAnyBackground) || busyExporting"
        @click="emit('clear-canvas')"
      >
        清空
      </Button>

      <Button
        type="button"
        variant="default"
        size="sm"
        :disabled="totalCanvasControls === 0 || busyExporting"
        @click="emit('export-pdf')"
      >
        <Download class="size-3.5" />
        {{ busyExporting ? "正在生成…" : `导出 PDF (${totalCanvasControls})` }}
      </Button>
    </template>
  </AppTopBar>
</template>
