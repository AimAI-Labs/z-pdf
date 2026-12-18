import { computed, onBeforeUnmount, ref, shallowRef, type Ref } from "vue";
import { toast } from "@/components/ui/toast";
import { parsePdfTemplateOnServer } from "../composerApi";
import {
  controlGroup,
  createCanvasInstanceFromSaved,
  parsedToSavedPayload,
} from "../controlFactory";
import { createUuid, saveControlsBatch } from "../idbStore";
import { parsePdfTemplate, renderPdfPagesAsBackgrounds, revokeBackgroundUrls } from "../pdfParser";
import type { CanvasPage, ParsedPdfControl, ParsedPdfTemplate, ParseMode } from "../types";

const MAX_IMPORT_BYTES = 25 * 1024 * 1024;

export interface UseTemplateImportOptions {
  currentPageIndex: Ref<number>;
  pages: Ref<CanvasPage[]>;
  selectedInstanceId: Ref<string | null>;
  exportFilename: Ref<string>;
  libraryTab: Ref<string>;
  controlTab: Ref<ParseMode>;
  searchKeyword: Ref<string>;
  refreshLibrary: (preferFolderId?: string) => Promise<void>;
}

export function useTemplateImport(options: UseTemplateImportOptions) {
  const busyParsing = ref(false);
  const pendingImportBytes = shallowRef<Uint8Array | null>(null);
  const pageBackgroundUrls = ref<string[]>([]);
  const showBackground = ref(true);
  const parsedTemplate = shallowRef<ParsedPdfTemplate | null>(null);
  const importDialogOpen = ref(false);

  const currentBackgroundUrl = computed(
    () => pageBackgroundUrls.value[options.currentPageIndex.value] ?? "",
  );
  const hasAnyBackground = computed(() => pageBackgroundUrls.value.some((url) => Boolean(url)));

  function clearBackgrounds(): void {
    if (pageBackgroundUrls.value.length > 0) {
      revokeBackgroundUrls(pageBackgroundUrls.value);
      pageBackgroundUrls.value = [];
    }
  }

  function removeBackgroundAt(index: number): void {
    if (index >= 0 && index < pageBackgroundUrls.value.length) {
      const removed = pageBackgroundUrls.value.splice(index, 1);
      revokeBackgroundUrls(removed);
    }
  }

  function appendEmptyBackground(): void {
    if (pageBackgroundUrls.value.length > 0) {
      pageBackgroundUrls.value.push("");
    }
  }

  async function importPdfFile(file: File): Promise<void> {
    if (file.size === 0) {
      toast.error("请选择有效的 PDF 文件。");
      return;
    }
    if (file.size > MAX_IMPORT_BYTES) {
      toast.error("PDF 模板超过 25 MiB 上限。");
      return;
    }
    busyParsing.value = true;
    try {
      const bytes = new Uint8Array(await file.arrayBuffer());
      pendingImportBytes.value = bytes;
      let result: ParsedPdfTemplate;
      try {
        result = await parsePdfTemplateOnServer(bytes, file.name, "BOTH");
        // Older servers treat unknown modes as AUTO.
        if (!result.tableCells) {
          const tables = await parsePdfTemplateOnServer(bytes, file.name, "TABLE_CELLS").catch(
            () => null,
          );
          if (tables?.source === "TABLE_CELLS") result.tableCells = tables;
        }
      } catch {
        result = await parsePdfTemplate(bytes, file.name);
      }
      parsedTemplate.value = result;
      importDialogOpen.value = true;
    } catch (err: unknown) {
      pendingImportBytes.value = null;
      toast.error(
        err instanceof Error ? err.message : "解析 PDF 模板失败，请确认文件未损坏且未加密。",
      );
    } finally {
      busyParsing.value = false;
    }
  }

  function closeImport() {
    importDialogOpen.value = false;
    pendingImportBytes.value = null;
    parsedTemplate.value = null;
  }

  async function attachPendingBackgrounds(bytes: Uint8Array | null): Promise<void> {
    if (!bytes) return;
    try {
      const urls = await renderPdfPagesAsBackgrounds(bytes, 1.5);
      clearBackgrounds();
      pageBackgroundUrls.value = urls;
      showBackground.value = true;
    } catch {
      toast.info("参考底图渲染失败，已仅铺入空白画布与控件。");
    }
  }

  async function handleImportUseBackgroundOnly(): Promise<void> {
    const tpl = parsedTemplate.value;
    if (!tpl) return;
    const bytes = pendingImportBytes.value;
    closeImport();

    clearBackgrounds();
    options.pages.value = (tpl.tableCells?.pages ?? tpl.pages).map((meta) => ({
      id: createUuid(),
      width: meta.width,
      height: meta.height,
      items: [],
    }));
    options.currentPageIndex.value = 0;
    options.selectedInstanceId.value = null;
    const base = tpl.filename.replace(/\.pdf$/i, "");
    options.exportFilename.value = `${base}-composed.pdf`;

    await attachPendingBackgrounds(bytes);
    options.libraryTab.value = "preset";
    toast.success("已载入参考底图，可从控件库添加预设控件进行对照排版并保存到文件夹。");
  }

  async function handleImportSave(payload: {
    folderId: string;
    controls: ParsedPdfControl[];
    mode: ParseMode;
    applyToCanvas: boolean;
    attachBackground: boolean;
  }): Promise<void> {
    const tpl = parsedTemplate.value;
    if (!tpl) return;
    try {
      const saved = await saveControlsBatch(
        payload.controls.map((item) => parsedToSavedPayload(payload.folderId, tpl.filename, item)),
      );
      const bytes = pendingImportBytes.value;
      closeImport();
      options.libraryTab.value = "project";
      options.searchKeyword.value = "";
      await options.refreshLibrary(payload.folderId);
      options.controlTab.value = payload.mode;

      if (payload.applyToCanvas) {
        clearBackgrounds();
        const pages =
          payload.mode === "TABLE_CELLS" && tpl.tableCells ? tpl.tableCells.pages : tpl.pages;
        const controls = saved.filter((ctrl) => controlGroup(ctrl) === payload.mode);
        const nextPages: CanvasPage[] = pages.map((meta) => ({
          id: createUuid(),
          width: meta.width,
          height: meta.height,
          items: [],
        }));
        for (const ctrl of controls) {
          const pageIdx = Math.max(0, Math.min((ctrl.templatePage ?? 1) - 1, nextPages.length - 1));
          const targetPage = nextPages[pageIdx]!;
          targetPage.items.push(
            createCanvasInstanceFromSaved(ctrl, targetPage, nextPages, { useTemplateCoords: true }),
          );
        }
        options.pages.value = nextPages;
        options.currentPageIndex.value = 0;
        options.selectedInstanceId.value = null;
        const base = tpl.filename.replace(/\.pdf$/i, "");
        options.exportFilename.value = `${base}-composed.pdf`;
        if (payload.attachBackground) {
          await attachPendingBackgrounds(bytes);
        }
        toast.success(`已保存 ${saved.length} 个控件，已将其中 ${controls.length} 个铺入画布。`);
      } else {
        toast.success(`已拆分并保存 ${saved.length} 个控件到文件夹。`);
      }
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "保存拆分控件失败。");
    }
  }

  onBeforeUnmount(() => {
    clearBackgrounds();
    pendingImportBytes.value = null;
  });

  return {
    busyParsing,
    closeImport,
    showBackground,
    parsedTemplate,
    importDialogOpen,
    currentBackgroundUrl,
    hasAnyBackground,
    clearBackgrounds,
    removeBackgroundAt,
    appendEmptyBackground,
    importPdfFile,
    handleImportUseBackgroundOnly,
    handleImportSave,
  };
}
