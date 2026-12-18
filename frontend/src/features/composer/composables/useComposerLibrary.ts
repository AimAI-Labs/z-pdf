import { computed, onMounted, ref, watch } from "vue";
import type { ConfirmDialogState } from "@/components/shared/useConfirmDialog";
import { toast } from "@/components/ui/toast";
import { controlGroup, canvasControlToSavedPayload, presetToSavedPayload } from "../controlFactory";
import {
  clearDatabase,
  createFolder,
  deleteControl,
  deleteFolder,
  listControlCountsByFolder,
  listControlsByFolder,
  listFolders,
  saveControl,
  updateFolder,
} from "../idbStore";
import { CONTROL_KIND_META, PRESET_CONTROLS, type PresetControlDefinition } from "../presets";
import type { CanvasControl, ParseMode, ProjectFolder, SavedControl } from "../types";

export function useComposerLibrary(openConfirm: (options: ConfirmDialogState) => void) {
  const folders = ref<ProjectFolder[]>([]);
  const folderCounts = ref<Record<string, number>>({});
  const activeFolderId = ref("");
  const folderControls = ref<SavedControl[]>([]);
  const libraryTab = ref("project");
  const controlTab = ref<ParseMode>("AUTO");
  const searchKeyword = ref("");

  const folderDialog = ref<{
    open: boolean;
    mode: "create" | "rename";
    targetId?: string;
    initialName?: string;
    initialDescription?: string;
  }>({ open: false, mode: "create" });

  const activeFolder = computed(() => folders.value.find((f) => f.id === activeFolderId.value));

  const controlsByMode = computed(() => {
    const groups: Record<ParseMode, SavedControl[]> = { AUTO: [], TABLE_CELLS: [] };
    const kw = searchKeyword.value.trim().toLowerCase();
    for (const item of folderControls.value) {
      if (
        !kw ||
        item.label.toLowerCase().includes(kw) ||
        item.name.toLowerCase().includes(kw) ||
        CONTROL_KIND_META[item.kind].label.toLowerCase().includes(kw)
      ) {
        groups[controlGroup(item)].push(item);
      }
    }
    return groups;
  });
  const activeControls = computed(() => controlsByMode.value[controlTab.value]);

  watch(folderControls, (controls) => {
    if (controls.length && !controls.some((item) => controlGroup(item) === controlTab.value)) {
      controlTab.value = controlGroup(controls[0]!);
    }
  });

  const filteredPresets = computed(() => {
    const kw = searchKeyword.value.trim().toLowerCase();
    if (!kw) return PRESET_CONTROLS;
    return PRESET_CONTROLS.filter(
      (item) =>
        item.title.toLowerCase().includes(kw) ||
        item.label.toLowerCase().includes(kw) ||
        item.description.toLowerCase().includes(kw),
    );
  });

  async function refreshLibrary(preferFolderId?: string): Promise<void> {
    let all = await listFolders();
    if (all.length === 0) {
      const initial = await createFolder("默认项目", "保存常用或拆分提取的 PDF 表单控件");
      all = [initial];
    }
    folders.value = all;
    folderCounts.value = await listControlCountsByFolder();

    const target =
      (preferFolderId && all.some((f) => f.id === preferFolderId) && preferFolderId) ||
      (activeFolderId.value &&
        all.some((f) => f.id === activeFolderId.value) &&
        activeFolderId.value) ||
      all[0]!.id;

    activeFolderId.value = target;
    folderControls.value = await listControlsByFolder(target);
  }

  function openCreateFolder(): void {
    folderDialog.value = { open: true, mode: "create", initialName: "", initialDescription: "" };
  }

  function openRenameFolder(folder: ProjectFolder): void {
    folderDialog.value = {
      open: true,
      mode: "rename",
      targetId: folder.id,
      initialName: folder.name,
      initialDescription: folder.description ?? "",
    };
  }

  async function handleFolderSubmit(payload: { name: string; description: string }): Promise<void> {
    const current = folderDialog.value;
    try {
      if (current.mode === "create") {
        const created = await createFolder(payload.name, payload.description);
        folderDialog.value.open = false;
        libraryTab.value = "project";
        await refreshLibrary(created.id);
        toast.success(`已创建项目文件夹「${created.name}」。`);
      } else if (current.targetId) {
        const updated = await updateFolder(current.targetId, payload);
        folderDialog.value.open = false;
        await refreshLibrary(updated.id);
        toast.success("已更新项目文件夹信息。");
      }
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "保存项目文件夹失败。");
    }
  }

  function requestDeleteFolder(folder: ProjectFolder): void {
    if (folders.value.length <= 1) {
      toast.info("至少保留一个项目文件夹。");
      return;
    }
    openConfirm({
      title: `删除文件夹「${folder.name}」？`,
      description:
        "删除后，该文件夹内保存的所有拆分与自定义控件都将从浏览器 IndexedDB 中永久移除。",
      confirmText: "确认删除",
      confirmVariant: "destructive",
      accept: async () => {
        await deleteFolder(folder.id);
        await refreshLibrary();
        toast.info(`已删除文件夹「${folder.name}」。`);
      },
    });
  }

  async function handleInlineCreateFolder(name: string): Promise<void> {
    try {
      const created = await createFolder(name);
      await refreshLibrary(created.id);
      toast.success(`已创建文件夹「${created.name}」。`);
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "创建文件夹失败。");
    }
  }

  async function savePresetToFolder(preset: PresetControlDefinition): Promise<void> {
    if (!activeFolderId.value) return;
    try {
      await saveControl(presetToSavedPayload(activeFolderId.value, preset));
      await refreshLibrary(activeFolderId.value);
      toast.success(`已收藏「${preset.title}」到「${activeFolder.value?.name ?? ""}」。`);
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "收藏控件失败。");
    }
  }

  async function saveCanvasItemToFolder(item: CanvasControl, pageNumber: number): Promise<void> {
    if (!activeFolderId.value) return;
    try {
      await saveControl(canvasControlToSavedPayload(activeFolderId.value, item, pageNumber));
      await refreshLibrary(activeFolderId.value);
      toast.success(`已存入「${activeFolder.value?.name ?? ""}」项目库。`);
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "保存控件失败。");
    }
  }

  async function removeSavedControl(ctrl: SavedControl): Promise<void> {
    try {
      await deleteControl(ctrl.id);
      await refreshLibrary(activeFolderId.value);
      toast.info(`已删除控件「${ctrl.label}」。`);
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "删除控件失败。");
    }
  }

  function requestClearDatabase(): void {
    const folderTotal = folders.value.length;
    const controlTotal = Object.values(folderCounts.value).reduce((sum, count) => sum + count, 0);
    openConfirm({
      title: "清空本地控件库数据库？",
      description: `当前共有 ${folderTotal} 个项目文件夹、${controlTotal} 个已保存控件。清空后将永久删除浏览器 IndexedDB 中的所有项目文件夹与控件，并恢复为初始「默认项目」文件夹（不会影响当前画布内容）。`,
      confirmText: "确认清空",
      confirmVariant: "destructive",
      accept: async () => {
        try {
          await clearDatabase();
          activeFolderId.value = "";
          searchKeyword.value = "";
          await refreshLibrary();
          toast.success("已清空本地控件库数据库，并恢复默认项目文件夹。");
        } catch (err: unknown) {
          toast.error(err instanceof Error ? err.message : "清空本地数据库失败。");
        }
      },
    });
  }

  watch(activeFolderId, async (nextId) => {
    if (!nextId) {
      folderControls.value = [];
      return;
    }
    folderControls.value = await listControlsByFolder(nextId);
  });

  onMounted(() => {
    refreshLibrary().catch((err: unknown) => {
      toast.error(err instanceof Error ? err.message : "初始化本地控件库失败。");
    });
  });

  return {
    folders,
    folderCounts,
    activeFolderId,
    controlTab,
    activeControls,
    libraryTab,
    searchKeyword,
    folderDialog,
    activeFolder,
    controlsByMode,
    filteredPresets,
    refreshLibrary,
    openCreateFolder,
    openRenameFolder,
    handleFolderSubmit,
    requestDeleteFolder,
    handleInlineCreateFolder,
    savePresetToFolder,
    saveCanvasItemToFolder,
    removeSavedControl,
    requestClearDatabase,
  };
}
