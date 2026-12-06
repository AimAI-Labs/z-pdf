import { computed, onBeforeUnmount, ref, shallowRef, type Ref } from "vue";
import { toast } from "@/components/ui/toast";
import { parsePdfTemplateOnServer } from "../composerApi";
import { createCanvasInstanceFromSaved, parsedToSavedPayload } from "../controlFactory";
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
  refreshLibrary: (preferFolderId?: string) => Promise<void>;
}

export function useTemplateImport(options: UseTemplateImportOptions) {
  const busyParsing = ref(false);
  const pendingImportBytes = shallowRef<Uint8Array | null>(null);
  const pendingImportFilename = ref("");
  const parseMode = ref<ParseMode>("AUTO");
  const reparsingMode = ref(false);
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
      pendingImportFilename.value = file.name;
      parseMode.value = "AUTO";
      let result: ParsedPdfTemplate;
      try {
        result = await parsePdfTemplateOnServer(bytes, file.name, "AUTO");
      } catch {
        result = await parsePdfTemplate(bytes, file.name);
      }
      parsedTemplate.value = result;
      importDialogOpen.value = true;
    } catch (err: unknown) {
      pendingImportBytes.value = null;
      pendingImportFilename.value = "";
      toast.error(
        err instanceof Error ? err.message : "解析 PDF 模板失败，请确认文件未损坏且未加密。",
      );
    } finally {
      busyParsing.value = false;
    }
  }

  async function handleChangeParseMode(mode: ParseMode): Promise<void> {
    const bytes = pendingImportBytes.value;
    if (!bytes || reparsingMode.value) return;
    reparsingMode.value = true;
    const filename =
      pendingImportFilename.value || parsedTemplate.value?.filename || "template.pdf";
    try {
      const result = await parsePdfTemplateOnServer(bytes, filename, mode);
      parseMode.value = mode;
      parsedTemplate.value = result;
    } catch (err: unknown) {
      if (mode === "AUTO") {
        try {
          const fallback = await parsePdfTemplate(bytes, filename);
          parseMode.value = "AUTO";
          parsedTemplate.value = fallback;
          return;
        } catch {
          // 交由下方统一报错
        }
      }
      toast.error(
        err instanceof Error
          ? err.message
          : mode === "TABLE_CELLS"
            ? "按表格框线拆分需要后端解析服务可用，请检查连接后重试。"
            : "切换解析模式失败。",
      );
    } finally {
      reparsingMode.value = false;
    }
  }

  async function attachPendingBackgrounds(): Promise<void> {
    const bytes = pendingImportBytes.value;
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
    importDialogOpen.value = false;

    options.pages.value = tpl.pages.map((meta) => ({
      id: createUuid(),
      width: meta.width,
      height: meta.height,
      items: [],
    }));
    options.currentPageIndex.value = 0;
    options.selectedInstanceId.value = null;
    const base = tpl.filename.replace(/\.pdf$/i, "");
    options.exportFilename.value = `${base}-composed.pdf`;

    await attachPendingBackgrounds();
    options.libraryTab.value = "preset";
    toast.success("已载入参考底图，可直接从左侧拖放预设控件进行对照排版并保存到文件夹。");
  }

  async function handleImportSave(payload: {
    folderId: string;
    controls: ParsedPdfControl[];
    applyToCanvas: boolean;
    attachBackground: boolean;
  }): Promise<void> {
    const tpl = parsedTemplate.value;
    if (!tpl) return;
    try {
      const saved = await saveControlsBatch(
        payload.controls.map((item) => parsedToSavedPayload(payload.folderId, tpl.filename, item)),
      );
      importDialogOpen.value = false;
      options.libraryTab.value = "project";
      await options.refreshLibrary(payload.folderId);

      if (payload.applyToCanvas) {
        clearBackgrounds();
        const nextPages: CanvasPage[] = tpl.pages.map((meta) => ({
          id: createUuid(),
          width: meta.width,
          height: meta.height,
          items: [],
        }));
        for (const ctrl of saved) {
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
          await attachPendingBackgrounds();
        }
        toast.success(`已保存 ${saved.length} 个控件到文件夹并铺入画布。`);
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
    parseMode,
    reparsingMode,
    showBackground,
    parsedTemplate,
    importDialogOpen,
    currentBackgroundUrl,
    hasAnyBackground,
    clearBackgrounds,
    removeBackgroundAt,
    appendEmptyBackground,
    importPdfFile,
    handleChangeParseMode,
    handleImportUseBackgroundOnly,
    handleImportSave,
  };
}
