import { computed, onBeforeUnmount, ref, shallowRef, type Ref } from "vue";
import type { ConfirmDialogState } from "@/components/shared/useConfirmDialog";
import { toast } from "@/components/ui/toast";
import { triggerPdfDownload } from "@/lib/download";
import { exportComposedPdf, type ComposedPdf } from "../composerApi";
import {
  cloneCanvasControl,
  createCanvasInstanceFromPreset,
  createCanvasInstanceFromSaved,
} from "../controlFactory";
import { createUuid } from "../idbStore";
import { PAGE_PRESETS, PRESET_CONTROLS, type PresetControlDefinition } from "../presets";
import type { CanvasControl, CanvasPage, SavedControl } from "../types";

export interface UseComposerDocumentOptions {
  activeControls: Ref<SavedControl[]>;
  hasAnyBackground: Ref<boolean>;
  clearBackgrounds: () => void;
  removeBackgroundAt: (index: number) => void;
  appendEmptyBackground?: () => void;
  openConfirm: (options: ConfirmDialogState) => void;
}

export function useComposerDocument(options: UseComposerDocumentOptions) {
  const pages = ref<CanvasPage[]>([{ id: createUuid(), width: 595, height: 842, items: [] }]);
  const currentPageIndex = ref(0);
  const selectedInstanceId = ref<string | null>(null);
  const exportFilename = ref("composed-form.pdf");
  const snapToGrid = ref(true);
  const exportRequest = shallowRef<AbortController>();
  const busyExporting = computed(() => Boolean(exportRequest.value));
  const previewOpen = ref(false);
  const preview = shallowRef<ComposedPdf>();

  function closePreview() {
    previewOpen.value = false;
    preview.value = undefined;
    exportRequest.value?.abort();
    exportRequest.value = undefined;
  }

  onBeforeUnmount(closePreview);

  const currentPage = computed(() => pages.value[currentPageIndex.value] ?? pages.value[0]!);
  const selectedControl = computed(
    () =>
      currentPage.value.items.find((item) => item.instanceId === selectedInstanceId.value) ?? null,
  );
  const totalCanvasControls = computed(() =>
    pages.value.reduce((acc, p) => acc + p.items.length, 0),
  );
  const currentPagePresetId = computed(() => {
    const { width, height } = currentPage.value;
    const match = PAGE_PRESETS.find(
      (p) =>
        (p.width === width && p.height === height) || (p.width === height && p.height === width),
    );
    return match?.id ?? "CUSTOM";
  });

  function addSavedControlToCanvas(ctrl: SavedControl, opts?: { x?: number; y?: number }): void {
    const page = currentPage.value;
    const instance = createCanvasInstanceFromSaved(ctrl, page, pages.value, opts);
    page.items.push(instance);
    selectedInstanceId.value = instance.instanceId;
  }

  function addPresetToCanvas(
    preset: PresetControlDefinition,
    opts?: { x?: number; y?: number },
  ): void {
    const page = currentPage.value;
    const instance = createCanvasInstanceFromPreset(preset, page, pages.value, opts);
    page.items.push(instance);
    selectedInstanceId.value = instance.instanceId;
  }

  function applyAllFolderControlsToCanvas(): void {
    if (options.activeControls.value.length === 0) return;
    const page = currentPage.value;
    for (const ctrl of options.activeControls.value) {
      const instance = createCanvasInstanceFromSaved(ctrl, page, pages.value, {
        useTemplateCoords: true,
      });
      page.items.push(instance);
    }
    selectedInstanceId.value = page.items[page.items.length - 1]?.instanceId ?? null;
    toast.success(`已将当前列表中的 ${options.activeControls.value.length} 个控件铺入当前页。`);
  }

  function handleCanvasDrop(payload: {
    kind: "saved" | "preset";
    key: string;
    x: number;
    y: number;
  }): void {
    if (payload.kind === "saved") {
      const found = options.activeControls.value.find((c) => c.id === payload.key);
      if (found) {
        addSavedControlToCanvas(found, {
          x: Math.max(0, payload.x - found.width / 2),
          y: Math.max(0, payload.y - found.height / 2),
        });
      }
      return;
    }
    const preset = PRESET_CONTROLS.find((p) => p.key === payload.key);
    if (preset) {
      addPresetToCanvas(preset, {
        x: Math.max(0, payload.x - preset.width / 2),
        y: Math.max(0, payload.y - preset.height / 2),
      });
    }
  }

  function updateCanvasItem(instanceId: string, patch: Partial<CanvasControl>): void {
    const target = currentPage.value.items.find((i) => i.instanceId === instanceId);
    if (!target) return;
    Object.assign(target, patch);
  }

  function duplicateCanvasItem(instanceId: string): void {
    const page = currentPage.value;
    const source = page.items.find((i) => i.instanceId === instanceId);
    if (!source) return;
    const copy = cloneCanvasControl(source, page, pages.value);
    page.items.push(copy);
    selectedInstanceId.value = copy.instanceId;
  }

  function removeCanvasItem(instanceId: string): void {
    const page = currentPage.value;
    page.items = page.items.filter((i) => i.instanceId !== instanceId);
    if (selectedInstanceId.value === instanceId) {
      selectedInstanceId.value = null;
    }
  }

  function changePagePreset(presetId: string): void {
    const preset = PAGE_PRESETS.find((p) => p.id === presetId);
    if (!preset) return;
    const page = currentPage.value;
    const isLandscape = page.width > page.height;
    page.width = isLandscape ? preset.height : preset.width;
    page.height = isLandscape ? preset.width : preset.height;
  }

  function toggleOrientation(): void {
    const page = currentPage.value;
    const w = page.width;
    page.width = page.height;
    page.height = w;
  }

  function addPage(): void {
    const cur = currentPage.value;
    pages.value.push({
      id: createUuid(),
      width: cur.width,
      height: cur.height,
      items: [],
    });
    options.appendEmptyBackground?.();
    currentPageIndex.value = pages.value.length - 1;
    selectedInstanceId.value = null;
  }

  function removeCurrentPage(): void {
    if (pages.value.length <= 1) return;
    const removeIdx = currentPageIndex.value;
    pages.value.splice(removeIdx, 1);
    options.removeBackgroundAt(removeIdx);
    currentPageIndex.value = Math.max(0, removeIdx - 1);
    selectedInstanceId.value = null;
  }

  function requestClearCanvas(): void {
    if (totalCanvasControls.value === 0 && !options.hasAnyBackground.value) return;
    options.openConfirm({
      title: "清空画布上的全部控件与底图？",
      description: "仅清除当前画布排版与内存底图，不会删除您保存在项目文件夹中的控件。",
      confirmText: "清空画布",
      confirmVariant: "destructive",
      accept: () => {
        options.clearBackgrounds();
        pages.value = [
          {
            id: createUuid(),
            width: currentPage.value.width,
            height: currentPage.value.height,
            items: [],
          },
        ];
        currentPageIndex.value = 0;
        selectedInstanceId.value = null;
      },
    });
  }

  async function handleExportPdf(showPreview = false): Promise<void> {
    if (busyExporting.value || previewOpen.value) return;
    if (totalCanvasControls.value === 0) {
      toast.info("请先向画布中添加至少一个控件。");
      return;
    }
    const request = new AbortController();
    exportRequest.value = request;
    previewOpen.value = showPreview;
    try {
      const result = await exportComposedPdf(
        {
          filename: exportFilename.value.trim() || "composed-form.pdf",
          pages: pages.value.map((page) => ({
            width: page.width,
            height: page.height,
            items: page.items.map(({ instanceId: _id, sourceId: _src, ...rest }) => rest),
          })),
        },
        request.signal,
      );
      if (request.signal.aborted) return;
      if (showPreview) {
        preview.value = result;
        return;
      }
      triggerPdfDownload(result.bytes, result.filename);
      if (result.fontWarning) toast.warning(result.fontWarning);
      toast.success(`已导出 ${result.pageCount} 页 PDF（${result.filename}）。`);
    } catch (err: unknown) {
      if (request.signal.aborted) return;
      previewOpen.value = false;
      toast.error(err instanceof Error ? err.message : "导出 PDF 失败。");
    } finally {
      if (exportRequest.value === request) exportRequest.value = undefined;
    }
  }

  return {
    pages,
    currentPageIndex,
    selectedInstanceId,
    exportFilename,
    snapToGrid,
    busyExporting,
    previewOpen,
    preview,
    closePreview,
    currentPage,
    selectedControl,
    totalCanvasControls,
    currentPagePresetId,
    addSavedControlToCanvas,
    addPresetToCanvas,
    applyAllFolderControlsToCanvas,
    handleCanvasDrop,
    updateCanvasItem,
    duplicateCanvasItem,
    removeCanvasItem,
    changePagePreset,
    toggleOrientation,
    addPage,
    removeCurrentPage,
    requestClearCanvas,
    handleExportPdf,
  };
}
