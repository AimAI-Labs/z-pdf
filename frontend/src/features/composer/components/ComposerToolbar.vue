<script setup lang="ts">
import {
  ArrowLeft,
  ChevronLeft,
  ChevronRight,
  Download,
  Eraser,
  Eye,
  EyeOff,
  FilePlus2,
  FileUp,
  FileSearch,
  FolderPlus,
  Grid,
  LoaderCircle,
  RotateCw,
  Trash2,
} from "@lucide/vue";
import { computed } from "vue";
import { RouterLink } from "vue-router";
import AppTopBar from "@/components/shared/AppTopBar.vue";
import ToolbarOverflow from "@/components/shared/ToolbarOverflow.vue";
import { Button } from "@/components/ui/button";
import { ZOOM_PRESETS } from "../../workbench/previewZoom";
import { PAGE_PRESETS } from "../presets";
import { CAPSULE_GROUP_CLASS, CAPSULE_ICON_BUTTON_CLASS } from "../composerUi";
import ComposerSelect from "./ComposerSelect.vue";

const exportFilename = defineModel<string>("exportFilename", { required: true });
const zoom = defineModel<number | "fit">("zoom", { required: true });

const props = defineProps<{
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
  "preview-pdf": [];
  "export-pdf": [];
}>();

const presetOptions = computed(() => [
  ...PAGE_PRESETS.map((preset) => ({ value: preset.id, label: preset.id })),
  ...(props.currentPagePresetId === "CUSTOM" ? [{ value: "CUSTOM", label: "自定义" }] : []),
]);

const zoomValue = computed({
  get: () => (zoom.value === "fit" ? "fit" : String(zoom.value)),
  set: (value: string) => {
    zoom.value = value === "fit" ? "fit" : Number(value);
  },
});

const ZOOM_OPTIONS = [
  { value: "fit", label: "适合宽度" },
  ...ZOOM_PRESETS.map((level) => ({ value: String(level), label: `${level * 100}%` })),
];
</script>

<template>
  <AppTopBar>
    <template #left>
      <Button as-child variant="outline" size="icon" class="shrink-0">
        <RouterLink :to="{ name: 'workbench' }" aria-label="返回工作台" title="返回工作台">
          <ArrowLeft aria-hidden="true" />
        </RouterLink>
      </Button>
      <div class="flex min-w-0 shrink items-center gap-2">
        <h1
          class="min-w-0 truncate font-display text-[16px] font-semibold tracking-[-0.018em] text-foreground"
        >
          <span class="max-sm:hidden">表单控件</span>拼装器
        </h1>
      </div>
    </template>

    <template #right>
      <ToolbarOverflow label="页面与画布设置">
        <template #settings>
          <label class="flex items-center gap-2 text-[12px]">
            <span class="shrink-0 min-[1100px]:hidden">文件名</span>
            <input
              v-model="exportFilename"
              type="text"
              aria-label="导出 PDF 文件名"
              class="h-8 w-36 min-w-0 max-[1100px]:h-11 max-[1100px]:flex-1 max-[1100px]:text-base rounded-sm border border-input bg-card px-2.5 text-[12px] tracking-[-0.01em] text-foreground transition-colors duration-150 focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring"
            />
          </label>
          <div :class="CAPSULE_GROUP_CLASS">
            <ComposerSelect
              variant="capsule"
              :model-value="currentPagePresetId"
              :options="presetOptions"
              aria-label="纸张规格"
              @update:model-value="emit('change-preset', $event)"
            />
            <button
              type="button"
              :class="CAPSULE_ICON_BUTTON_CLASS"
              title="切换横/纵向"
              aria-label="切换页面方向"
              @click="emit('toggle-orientation')"
            >
              <RotateCw class="size-3.5" aria-hidden="true" />
            </button>
          </div>
          <div :class="CAPSULE_GROUP_CLASS">
            <button
              type="button"
              :class="CAPSULE_ICON_BUTTON_CLASS"
              :disabled="currentPageIndex === 0"
              aria-label="上一页"
              title="上一页"
              @click="emit('prev-page')"
            >
              <ChevronLeft class="size-3.5" aria-hidden="true" />
            </button>
            <span class="px-1 text-[11px] font-medium tabular-nums text-foreground">
              {{ currentPageIndex + 1 }} / {{ pageCount }}
            </span>
            <button
              type="button"
              :class="CAPSULE_ICON_BUTTON_CLASS"
              :disabled="currentPageIndex >= pageCount - 1"
              aria-label="下一页"
              title="下一页"
              @click="emit('next-page')"
            >
              <ChevronRight class="size-3.5" aria-hidden="true" />
            </button>
            <button
              type="button"
              :class="[CAPSULE_ICON_BUTTON_CLASS, 'text-primary hover:bg-primary/10']"
              title="新增一页"
              aria-label="新增一页"
              @click="emit('add-page')"
            >
              <FilePlus2 class="size-3.5" aria-hidden="true" />
            </button>
            <button
              v-if="pageCount > 1"
              type="button"
              :class="[CAPSULE_ICON_BUTTON_CLASS, 'hover:bg-destructive/10 hover:text-destructive']"
              title="删除当前页"
              aria-label="删除当前页"
              @click="emit('remove-page')"
            >
              <Trash2 class="size-3.5" aria-hidden="true" />
            </button>
          </div>

          <div :class="CAPSULE_GROUP_CLASS">
            <ComposerSelect
              v-model="zoomValue"
              variant="capsule"
              :options="ZOOM_OPTIONS"
              aria-label="画布缩放比例"
            />
            <button
              type="button"
              :class="[
                CAPSULE_ICON_BUTTON_CLASS,
                snapToGrid
                  ? 'bg-primary/10 text-primary hover:bg-primary/15 hover:text-primary'
                  : '',
              ]"
              aria-label="网格对齐"
              :aria-pressed="snapToGrid"
              title="8pt 网格对齐"
              @click="emit('toggle-snap')"
            >
              <Grid class="size-3.5" aria-hidden="true" />
            </button>
          </div>

          <div v-if="hasAnyBackground" :class="CAPSULE_GROUP_CLASS">
            <button
              type="button"
              :class="CAPSULE_ICON_BUTTON_CLASS"
              :aria-label="showBackground ? '隐藏底图' : '显示底图'"
              :title="showBackground ? '隐藏底图' : '显示底图'"
              @click="emit('toggle-background')"
            >
              <Eye v-if="showBackground" class="size-3.5 text-primary" aria-hidden="true" />
              <EyeOff v-else class="size-3.5" aria-hidden="true" />
            </button>
            <button
              type="button"
              :class="[CAPSULE_ICON_BUTTON_CLASS, 'hover:bg-destructive/10 hover:text-destructive']"
              title="移除参考底图"
              aria-label="移除参考底图"
              @click="emit('clear-backgrounds')"
            >
              <Trash2 class="size-3.5" aria-hidden="true" />
            </button>
          </div>
        </template>
        <Button
          type="button"
          variant="outline"
          size="icon"
          aria-label="新建项目文件夹"
          title="新建项目文件夹"
          @click="emit('create-folder')"
        >
          <FolderPlus aria-hidden="true" />
        </Button>

        <Button
          type="button"
          variant="outline"
          size="icon"
          aria-label="清空画布"
          title="清空画布"
          :disabled="(totalCanvasControls === 0 && !hasAnyBackground) || busyExporting"
          @click="emit('clear-canvas')"
        >
          <Eraser aria-hidden="true" />
        </Button>
        <span
          aria-hidden="true"
          class="max-[1100px]:hidden mx-0.5 h-5 w-px shrink-0 bg-foreground/10"
        />
      </ToolbarOverflow>
      <Button
        type="button"
        variant="secondary-pill"
        size="sm"
        class="h-8 min-h-8 px-2.5 text-[12px]"
        :aria-label="busyParsing ? '正在拆分模板' : '导入模板'"
        :title="busyParsing ? '正在拆分模板' : '导入模板'"
        :disabled="busyParsing || busyExporting"
        @click="emit('import-template')"
      >
        <LoaderCircle v-if="busyParsing" class="motion-safe:animate-spin" aria-hidden="true" />
        <FileUp v-else aria-hidden="true" />
        <span class="hidden 2xl:inline">{{ busyParsing ? "拆分中" : "导入模板" }}</span>
      </Button>

      <Button
        type="button"
        variant="outline"
        size="icon"
        title="导出预览 (Ctrl / ⌘ + P)"
        aria-label="导出预览"
        aria-keyshortcuts="Control+P Meta+P"
        :disabled="totalCanvasControls === 0 || busyParsing || busyExporting"
        @click="emit('preview-pdf')"
      >
        <FileSearch aria-hidden="true" />
      </Button>

      <Button
        type="button"
        variant="default"
        size="sm"
        class="h-8 min-h-8 px-3 text-[12px]"
        :aria-label="busyExporting ? '正在生成 PDF' : '导出 PDF'"
        :title="busyExporting ? '正在生成 PDF' : `导出 PDF（${totalCanvasControls} 个控件）`"
        :disabled="totalCanvasControls === 0 || busyExporting"
        @click="emit('export-pdf')"
      >
        <LoaderCircle v-if="busyExporting" class="motion-safe:animate-spin" aria-hidden="true" />
        <Download v-else aria-hidden="true" />
        <span class="hidden 2xl:inline">{{ busyExporting ? "生成中" : "导出 PDF" }}</span>
      </Button>
    </template>
  </AppTopBar>
</template>

<style scoped>
@media (width < 1100px) {
  .composer-controls {
    height: auto;
    justify-content: space-between;
  }
  .composer-controls button:not([role="combobox"]) {
    width: 2.75rem;
    height: 2.75rem;
  }
  .composer-controls button[role="combobox"] {
    flex: 1;
    width: auto;
    height: 2.75rem;
    min-height: 2.75rem;
    padding-inline: 0.75rem;
    font-size: 1rem;
  }
}
</style>
