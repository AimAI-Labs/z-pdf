<script setup lang="ts">
import { Library, PanelsTopLeft, SlidersHorizontal } from "@lucide/vue";
import {
  RadioGroupItem,
  RadioGroupRoot,
  SplitterGroup,
  SplitterPanel,
  SplitterResizeHandle,
} from "reka-ui";
import { computed, onBeforeUnmount, onMounted, ref, useTemplateRef } from "vue";
import ConfirmDialog from "@/components/shared/ConfirmDialog.vue";
import FileDropOverlay from "@/components/shared/FileDropOverlay.vue";
import { useConfirmDialog } from "@/components/shared/useConfirmDialog";
import { toast } from "@/components/ui/toast";
import { useFileDrop } from "@/lib/fileDrop";
import { useCompactLayout } from "@/lib/useCompactLayout";
import ExportPreviewDialog from "./ExportPreviewDialog.vue";
import ComposerCanvas from "./ComposerCanvas.vue";
import ControlInspector from "./ControlInspector.vue";
import FolderDialog from "./FolderDialog.vue";
import ImportTemplateDialog from "./ImportTemplateDialog.vue";
import ComposerToolbar from "./components/ComposerToolbar.vue";
import ControlLibrarySidebar from "./components/ControlLibrarySidebar.vue";
import { useComposerDocument } from "./composables/useComposerDocument";
import { useComposerLibrary } from "./composables/useComposerLibrary";
import { useTemplateImport } from "./composables/useTemplateImport";
import type { CanvasControl, ControlSize } from "./types";

const templateFileInput = useTemplateRef<HTMLInputElement>("templateFileInput");
const panes = [
  { id: "library", label: "控件库", icon: Library },
  { id: "canvas", label: "画布", icon: PanelsTopLeft },
  { id: "inspector", label: "属性", icon: SlidersHorizontal },
] as const;
const activePane = ref("library");
const dragSize = ref<ControlSize | null>(null);
const compact = useCompactLayout();
const zoom = ref<number | "fit">();
const canvasZoom = computed({
  get: () => zoom.value ?? (compact.value ? "fit" : 1),
  set: (value: number | "fit") => {
    zoom.value = value;
  },
});

const {
  confirmation: confirmDialog,
  openConfirm,
  closeConfirm,
  handleCloseAutoFocus: handleConfirmCloseAutoFocus,
} = useConfirmDialog();

const library = useComposerLibrary(openConfirm);
const activeFolderName = computed(() => library.activeFolder.value?.name ?? "默认项目");

let importRef: ReturnType<typeof useTemplateImport> | undefined;

const doc = useComposerDocument({
  activeControls: library.activeControls,
  hasAnyBackground: computed(() => importRef?.hasAnyBackground.value ?? false),
  clearBackgrounds: () => importRef?.clearBackgrounds(),
  removeBackgroundAt: (index) => importRef?.removeBackgroundAt(index),
  appendEmptyBackground: () => importRef?.appendEmptyBackground(),
  openConfirm,
});

const selectedFavorited = computed(() => Boolean(library.findFavorite(doc.selectedControl.value)));

function toggleFavorite(item: CanvasControl) {
  return library.toggleFavorite(item, doc.currentPageIndex.value + 1);
}

function saveToFolder(item: CanvasControl) {
  return library.saveCanvasItemToFolder(item, doc.currentPageIndex.value + 1);
}

const templateImport = useTemplateImport({
  currentPageIndex: doc.currentPageIndex,
  pages: doc.pages,
  selectedInstanceId: doc.selectedInstanceId,
  exportFilename: doc.exportFilename,
  libraryTab: library.libraryTab,
  controlTab: library.controlTab,
  searchKeyword: library.searchKeyword,
  refreshLibrary: library.refreshLibrary,
});
importRef = templateImport;

const anyDialogOpen = computed(
  () =>
    doc.previewOpen.value ||
    library.folderDialog.value.open ||
    templateImport.importDialogOpen.value ||
    Boolean(confirmDialog.value),
);

function handlePreviewShortcut(event: KeyboardEvent) {
  if (
    event.defaultPrevented ||
    event.isComposing ||
    event.altKey ||
    event.shiftKey ||
    !(event.ctrlKey || event.metaKey) ||
    event.key.toLowerCase() !== "p"
  )
    return;
  event.preventDefault();
  if (event.repeat || anyDialogOpen.value || templateImport.busyParsing.value) return;
  // Commit pending inline text and numeric edits before serializing the page.
  if (document.activeElement instanceof HTMLInputElement) document.activeElement.blur();
  void doc.handleExportPdf(true);
}

onMounted(() => window.addEventListener("keydown", handlePreviewShortcut, true));
onBeforeUnmount(() => window.removeEventListener("keydown", handlePreviewShortcut, true));

function triggerImportPick() {
  if (templateImport.busyParsing.value || doc.busyExporting.value) return;
  templateFileInput.value?.click();
}

function onTemplateFileSelected(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (file) {
    void templateImport.importPdfFile(file);
  }
}

const { dragging, handlers: dropHandlers } = useFileDrop({
  disabled: () =>
    templateImport.busyParsing.value || doc.busyExporting.value || anyDialogOpen.value,
  onFile: (file) => {
    void templateImport.importPdfFile(file);
  },
  onError: (msg) => {
    toast.error(msg);
  },
});
</script>

<template>
  <div
    class="composer-shell relative flex h-dvh w-full flex-col bg-background text-foreground"
    v-on="dropHandlers"
  >
    <FileDropOverlay
      :visible="dragging"
      title="松开鼠标以解析 PDF 模板并拆分控件"
      description="支持标准 AcroForm、XFA 表单、表格/下划线排版及扫描件底图对照（上限 25 MiB）"
    />

    <input
      ref="templateFileInput"
      type="file"
      accept="application/pdf,.pdf"
      class="sr-only"
      @change="onTemplateFileSelected"
    />

    <ComposerToolbar
      v-model:export-filename="doc.exportFilename.value"
      v-model:zoom="canvasZoom"
      :current-page-preset-id="doc.currentPagePresetId.value"
      :current-page-index="doc.currentPageIndex.value"
      :page-count="doc.pages.value.length"
      :snap-to-grid="doc.snapToGrid.value"
      :has-any-background="templateImport.hasAnyBackground.value"
      :show-background="templateImport.showBackground.value"
      :busy-parsing="templateImport.busyParsing.value"
      :busy-exporting="doc.busyExporting.value"
      :total-canvas-controls="doc.totalCanvasControls.value"
      @change-preset="doc.changePagePreset"
      @toggle-orientation="doc.toggleOrientation"
      @prev-page="
        doc.currentPageIndex.value -= 1;
        doc.selectedInstanceId.value = null;
      "
      @next-page="
        doc.currentPageIndex.value += 1;
        doc.selectedInstanceId.value = null;
      "
      @add-page="doc.addPage"
      @remove-page="doc.removeCurrentPage"
      @toggle-snap="doc.snapToGrid.value = !doc.snapToGrid.value"
      @toggle-background="
        templateImport.showBackground.value = !templateImport.showBackground.value
      "
      @clear-backgrounds="templateImport.clearBackgrounds"
      @create-folder="library.openCreateFolder"
      @import-template="triggerImportPick"
      @clear-canvas="doc.requestClearCanvas"
      @preview-pdf="doc.handleExportPdf(true)"
      @export-pdf="doc.handleExportPdf()"
    />

    <RadioGroupRoot
      v-model="activePane"
      orientation="horizontal"
      aria-label="拼装器视图"
      class="mx-3 my-2 flex shrink-0 gap-0.5 rounded-[10px] bg-muted p-[3px] min-[1100px]:hidden"
    >
      <RadioGroupItem
        v-for="pane in panes"
        :key="pane.id"
        :value="pane.id"
        :aria-controls="`composer-${pane.id}`"
        class="flex min-h-10 flex-1 items-center justify-center gap-1.5 rounded-[7px] border border-transparent px-3 text-[12px] font-normal tracking-[-0.01em] text-muted-foreground transition-colors duration-150 focus-visible:outline-2 focus-visible:outline-ring data-[state=checked]:border-foreground/[0.06] data-[state=checked]:bg-card data-[state=checked]:font-semibold data-[state=checked]:text-foreground"
      >
        <component :is="pane.icon" class="size-3.5" aria-hidden="true" />
        {{ pane.label }}
      </RadioGroupItem>
    </RadioGroupRoot>

    <div class="flex min-h-0 flex-1">
      <ControlLibrarySidebar
        id="composer-library"
        :class="{ 'max-[1100px]:hidden': activePane !== 'library' }"
        v-model:library-tab="library.libraryTab.value"
        v-model:search-keyword="library.searchKeyword.value"
        :folders="library.folders.value"
        :folder-counts="library.folderCounts.value"
        :active-folder="library.activeFolder.value"
        v-model:control-tab="library.controlTab.value"
        :controls-by-mode="library.controlsByMode.value"
        :filtered-favorites="library.filteredFavorites.value"
        :filtered-presets="library.filteredPresets.value"
        @drag-size="dragSize = $event"
        @select-folder="library.activeFolderId.value = $event"
        @create-folder="library.openCreateFolder"
        @clear-database="library.requestClearDatabase"
        @rename-folder="library.openRenameFolder"
        @delete-folder="library.requestDeleteFolder"
        @apply-all="
          doc.applyAllFolderControlsToCanvas();
          activePane = 'canvas';
        "
        @import-template="triggerImportPick"
        @add-saved="
          doc.addSavedControlToCanvas($event);
          activePane = 'canvas';
        "
        @remove-saved="library.removeSavedControl"
        @add-preset="
          doc.addPresetToCanvas($event);
          activePane = 'canvas';
        "
        @save-preset="library.savePresetToFolder"
      />

      <SplitterGroup
        :key="compact ? 'compact' : 'desktop'"
        direction="horizontal"
        :auto-save-id="compact ? null : 'zpdf.composer.inspectorWidth'"
        class="min-w-0 flex-1"
        :class="{ 'max-[1100px]:hidden!': activePane === 'library' }"
      >
        <SplitterPanel
          size-unit="px"
          :min-size="compact ? 0 : 300"
          class="flex min-w-0 max-[1100px]:flex-1!"
          :class="{ 'max-[1100px]:hidden': activePane !== 'canvas' }"
        >
          <ComposerCanvas
            id="composer-canvas"
            :page-width="doc.currentPage.value.width"
            :page-height="doc.currentPage.value.height"
            v-model:zoom="canvasZoom"
            :snap-to-grid="doc.snapToGrid.value"
            :items="doc.currentPage.value.items"
            :drag-size="dragSize"
            :selected-id="doc.selectedInstanceId.value"
            :favorited="selectedFavorited"
            :background-url="templateImport.currentBackgroundUrl.value"
            :show-background="templateImport.showBackground.value"
            :keyboard-disabled="anyDialogOpen || (activePane !== 'canvas' && compact)"
            @select="doc.selectedInstanceId.value = $event"
            @update-item="doc.updateCanvasItem"
            @duplicate-item="doc.duplicateCanvasItem"
            @toggle-favorite="toggleFavorite"
            @delete-item="doc.removeCanvasItem"
            @drop-library-item="doc.handleCanvasDrop"
          />
        </SplitterPanel>
        <SplitterResizeHandle
          v-if="!compact"
          aria-label="调整属性栏宽度"
          title="拖动调整属性栏宽度"
          class="group/splitter relative -mx-1 z-20 w-2 shrink-0 cursor-col-resize touch-none bg-transparent outline-none"
          @keydown.stop
        >
          <span
            aria-hidden="true"
            class="pointer-events-none absolute inset-y-0 left-1/2 w-px -translate-x-1/2 bg-transparent transition-colors duration-150 group-hover/splitter:bg-foreground/25 group-focus-visible/splitter:bg-foreground/35 group-data-[state=drag]/splitter:bg-primary/50"
          />
        </SplitterResizeHandle>
        <SplitterPanel
          size-unit="px"
          :default-size="300"
          :min-size="compact ? 0 : 256"
          class="min-w-0 max-[1100px]:flex-1!"
          :class="{ 'max-[1100px]:hidden': activePane !== 'inspector' }"
        >
          <ControlInspector
            id="composer-inspector"
            :item="doc.selectedControl.value"
            :page-items="doc.currentPage.value.items"
            :page-width="doc.currentPage.value.width"
            :page-height="doc.currentPage.value.height"
            :active-folder-name="activeFolderName"
            :favorited="selectedFavorited"
            @select="doc.selectedInstanceId.value = $event"
            @update="doc.updateCanvasItem"
            @duplicate="doc.duplicateCanvasItem"
            @save-to-folder="saveToFolder"
            @toggle-favorite="toggleFavorite"
            @remove="doc.removeCanvasItem"
          />
        </SplitterPanel>
      </SplitterGroup>
    </div>

    <ExportPreviewDialog
      v-if="doc.previewOpen.value"
      :pdf="doc.preview.value"
      @close="doc.closePreview"
    />

    <FolderDialog
      :open="library.folderDialog.value.open"
      :mode="library.folderDialog.value.mode"
      :initial-name="library.folderDialog.value.initialName"
      :initial-description="library.folderDialog.value.initialDescription"
      @close="library.folderDialog.value.open = false"
      @submit="library.handleFolderSubmit"
    />

    <ImportTemplateDialog
      :open="templateImport.importDialogOpen.value"
      :template="templateImport.parsedTemplate.value"
      :folders="library.folders.value"
      :active-folder-id="library.activeFolderId.value"
      @close="templateImport.closeImport"
      @create-folder="library.handleInlineCreateFolder"
      @use-background-only="
        templateImport.handleImportUseBackgroundOnly();
        activePane = 'canvas';
      "
      @save="
        templateImport.handleImportSave($event);
        activePane = $event.applyToCanvas ? 'canvas' : 'library';
      "
    />

    <ConfirmDialog
      :state="confirmDialog"
      @resolve="closeConfirm"
      @close-auto-focus="handleConfirmCloseAutoFocus"
    />
  </div>
</template>
