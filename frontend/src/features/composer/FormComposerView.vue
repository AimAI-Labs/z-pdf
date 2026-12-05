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
  FolderOpen,
  FolderPlus,
  Grid,
  LayoutGrid,
  Pencil,
  Plus,
  RotateCw,
  Search,
  Sparkles,
  Trash2,
  Upload,
} from "@lucide/vue";
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, useTemplateRef, watch } from "vue";
import { RouterLink } from "vue-router";
import ThemeToggle from "@/components/ThemeToggle.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogTitle,
} from "@/components/ui/alert-dialog";
import { Button } from "@/components/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { useFileDrop } from "@/lib/fileDrop";
import ComposerCanvas from "./ComposerCanvas.vue";
import ControlInspector from "./ControlInspector.vue";
import FolderDialog from "./FolderDialog.vue";
import ImportTemplateDialog from "./ImportTemplateDialog.vue";
import { exportComposedPdf, parsePdfTemplateOnServer, triggerPdfDownload } from "./composerApi";
import {
  createFolder,
  createUuid,
  deleteControl,
  deleteFolder,
  listControlCountsByFolder,
  listControlsByFolder,
  listFolders,
  saveControl,
  saveControlsBatch,
  updateFolder,
} from "./idbStore";
import { parsePdfTemplate, renderPdfPagesAsBackgrounds, revokeBackgroundUrls } from "./pdfParser";
import {
  CONTROL_KIND_META,
  PAGE_PRESETS,
  PRESET_CONTROLS,
  type PresetControlDefinition,
} from "./presets";
import type {
  CanvasControl,
  CanvasPage,
  ControlKind,
  ParsedPdfControl,
  ParsedPdfTemplate,
  ParseMode,
  ProjectFolder,
  SavedControl,
} from "./types";

const MAX_IMPORT_BYTES = 25 * 1024 * 1024;
const templateFileInput = useTemplateRef<HTMLInputElement>("templateFileInput");

const folders = ref<ProjectFolder[]>([]);
const folderCounts = ref<Record<string, number>>({});
const activeFolderId = ref("");
const folderControls = ref<SavedControl[]>([]);
const libraryTab = ref("project");
const searchKeyword = ref("");

const pages = ref<CanvasPage[]>([{ id: createUuid(), width: 595, height: 842, items: [] }]);
const currentPageIndex = ref(0);
const selectedInstanceId = ref<string | null>(null);
const exportFilename = ref("composed-form.pdf");
const zoom = ref(1);
const snapToGrid = ref(true);

const busyParsing = ref(false);
const busyExporting = ref(false);

const pendingImportBytes = shallowRef<Uint8Array | null>(null);
const pendingImportFilename = ref("");
const parseMode = ref<ParseMode>("AUTO");
const reparsingMode = ref(false);
const pageBackgroundUrls = ref<string[]>([]);
const showBackground = ref(true);

const folderDialog = ref<{
  open: boolean;
  mode: "create" | "rename";
  targetId?: string;
  initialName?: string;
  initialDescription?: string;
}>({ open: false, mode: "create" });

const parsedTemplate = shallowRef<ParsedPdfTemplate | null>(null);
const importDialogOpen = ref(false);

const confirmDialog = shallowRef<{
  title: string;
  description: string;
  confirmText: string;
  accept: () => void;
}>();

const currentPage = computed(() => pages.value[currentPageIndex.value] ?? pages.value[0]!);
const currentBackgroundUrl = computed(() => pageBackgroundUrls.value[currentPageIndex.value] ?? "");
const hasAnyBackground = computed(() => pageBackgroundUrls.value.some((url) => Boolean(url)));
const activeFolder = computed(() => folders.value.find((f) => f.id === activeFolderId.value));
const selectedControl = computed(
  () =>
    currentPage.value.items.find((item) => item.instanceId === selectedInstanceId.value) ?? null,
);
const totalCanvasControls = computed(() => pages.value.reduce((acc, p) => acc + p.items.length, 0));

const currentPagePresetId = computed(() => {
  const { width, height } = currentPage.value;
  const match = PAGE_PRESETS.find(
    (p) => (p.width === width && p.height === height) || (p.width === height && p.height === width),
  );
  return match?.id ?? "CUSTOM";
});

const filteredFolderControls = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase();
  if (!kw) return folderControls.value;
  return folderControls.value.filter(
    (item) =>
      item.label.toLowerCase().includes(kw) ||
      item.name.toLowerCase().includes(kw) ||
      CONTROL_KIND_META[item.kind].label.toLowerCase().includes(kw),
  );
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

function clearBackgrounds() {
  if (pageBackgroundUrls.value.length > 0) {
    revokeBackgroundUrls(pageBackgroundUrls.value);
    pageBackgroundUrls.value = [];
  }
}

async function refreshLibrary(preferFolderId?: string) {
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

onBeforeUnmount(() => {
  clearBackgrounds();
  pendingImportBytes.value = null;
});

function openCreateFolder() {
  folderDialog.value = { open: true, mode: "create", initialName: "", initialDescription: "" };
}

function openRenameFolder(folder: ProjectFolder) {
  folderDialog.value = {
    open: true,
    mode: "rename",
    targetId: folder.id,
    initialName: folder.name,
    initialDescription: folder.description ?? "",
  };
}

async function handleFolderSubmit(payload: { name: string; description: string }) {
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

function requestDeleteFolder(folder: ProjectFolder) {
  if (folders.value.length <= 1) {
    toast.info("至少保留一个项目文件夹。");
    return;
  }
  confirmDialog.value = {
    title: `删除文件夹「${folder.name}」？`,
    description: "删除后，该文件夹内保存的所有拆分与自定义控件都将从浏览器 IndexedDB 中永久移除。",
    confirmText: "确认删除",
    accept: async () => {
      await deleteFolder(folder.id);
      await refreshLibrary();
      toast.info(`已删除文件夹「${folder.name}」。`);
    },
  };
}

async function handleInlineCreateFolder(name: string) {
  try {
    const created = await createFolder(name);
    await refreshLibrary(created.id);
    toast.success(`已创建文件夹「${created.name}」。`);
  } catch (err: unknown) {
    toast.error(err instanceof Error ? err.message : "创建文件夹失败。");
  }
}

function triggerImportPick() {
  if (busyParsing.value || busyExporting.value) return;
  templateFileInput.value?.click();
}

function onTemplateFileSelected(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (file) {
    void importPdfFile(file);
  }
}

const { dragging, handlers: dropHandlers } = useFileDrop({
  disabled: () =>
    busyParsing.value ||
    busyExporting.value ||
    folderDialog.value.open ||
    importDialogOpen.value ||
    Boolean(confirmDialog.value),
  onFile: (file) => {
    void importPdfFile(file);
  },
  onError: (msg) => {
    toast.error(msg);
  },
});

async function importPdfFile(file: File) {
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

async function handleChangeParseMode(mode: ParseMode) {
  const bytes = pendingImportBytes.value;
  if (!bytes || reparsingMode.value) return;
  reparsingMode.value = true;
  const filename = pendingImportFilename.value || parsedTemplate.value?.filename || "template.pdf";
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

function nextUniqueNameOnCanvas(baseName: string): string {
  const existing = new Set(pages.value.flatMap((p) => p.items.map((i) => i.name)));
  if (!existing.has(baseName)) return baseName;
  let seq = 2;
  while (existing.has(`${baseName}_${seq}`)) seq += 1;
  return `${baseName}_${seq}`;
}

function normalizeControlFontSize(
  raw: number | undefined,
  kind: ControlKind,
  height: number,
): number {
  const fallback = kind === "LABEL" ? 12 : 10.5;
  if (typeof raw !== "number" || !Number.isFinite(raw) || raw <= 0) {
    return fallback;
  }
  if (raw > 48) {
    return Math.max(6, Math.min(48, Math.round(height * 0.65 * 10) / 10));
  }
  return Math.max(6, Math.min(48, Math.round(raw * 10) / 10));
}

function parsedToSavedPayload(folderId: string, templateName: string, item: ParsedPdfControl) {
  return {
    folderId,
    name: item.name,
    label: item.label,
    kind: item.kind,
    width: item.width,
    height: item.height,
    templateX: item.x,
    templateY: item.y,
    templatePage: item.pageNumber,
    defaultValue: item.defaultValue,
    required: item.required,
    readOnly: item.readOnly,
    maxLength: item.maxLength,
    fontSize: normalizeControlFontSize(item.fontSize, item.kind, item.height),
    bold: item.bold,
    align: item.align,
    labelPosition: item.labelPosition ?? "NONE",
    labelWidth: item.labelWidth,
    options: item.options ? item.options.map((o) => ({ ...o })) : undefined,
    radioDirection: item.radioDirection,
    placeholder: item.placeholder,
    borderWidth: item.borderWidth,
    blockTexts: item.blockTexts ? item.blockTexts.map((t) => ({ ...t })) : undefined,
    blockFields: item.blockFields ? item.blockFields.map((f) => ({ ...f })) : undefined,
    sourceTemplate: templateName,
  };
}

async function attachPendingBackgrounds() {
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

async function handleImportUseBackgroundOnly() {
  const tpl = parsedTemplate.value;
  if (!tpl) return;
  importDialogOpen.value = false;

  pages.value = tpl.pages.map((meta) => ({
    id: createUuid(),
    width: meta.width,
    height: meta.height,
    items: [],
  }));
  currentPageIndex.value = 0;
  selectedInstanceId.value = null;
  const base = tpl.filename.replace(/\.pdf$/i, "");
  exportFilename.value = `${base}-composed.pdf`;

  await attachPendingBackgrounds();
  libraryTab.value = "preset";
  toast.success("已载入参考底图，可直接从左侧拖放预设控件进行对照排版并保存到文件夹。");
}

async function handleImportSave(payload: {
  folderId: string;
  controls: ParsedPdfControl[];
  applyToCanvas: boolean;
  attachBackground: boolean;
}) {
  const tpl = parsedTemplate.value;
  if (!tpl) return;
  try {
    const saved = await saveControlsBatch(
      payload.controls.map((item) => parsedToSavedPayload(payload.folderId, tpl.filename, item)),
    );
    importDialogOpen.value = false;
    libraryTab.value = "project";
    await refreshLibrary(payload.folderId);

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
          createCanvasInstanceFromSaved(ctrl, targetPage, { useTemplateCoords: true }),
        );
      }
      pages.value = nextPages;
      currentPageIndex.value = 0;
      selectedInstanceId.value = null;
      const base = tpl.filename.replace(/\.pdf$/i, "");
      exportFilename.value = `${base}-composed.pdf`;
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

function findNextPlacement(
  page: CanvasPage,
  width: number,
  height: number,
): { x: number; y: number } {
  const count = page.items.length;
  const colOffset = (count % 5) * 16;
  const rowOffset = count * 36;
  const x = Math.min(Math.max(36 + colOffset, 0), Math.max(0, page.width - width));
  const y = Math.min(
    Math.max(40 + (rowOffset % Math.max(120, page.height - height - 60)), 0),
    Math.max(0, page.height - height),
  );
  return { x: Math.round(x), y: Math.round(y) };
}

function createCanvasInstanceFromSaved(
  ctrl: SavedControl,
  page: CanvasPage,
  opts?: { x?: number; y?: number; useTemplateCoords?: boolean },
): CanvasControl {
  const width = Math.min(ctrl.width, page.width);
  const height = Math.min(ctrl.height, page.height);
  let x: number;
  let y: number;
  if (opts?.x !== undefined && opts?.y !== undefined) {
    x = Math.max(0, Math.min(opts.x, Math.max(0, page.width - width)));
    y = Math.max(0, Math.min(opts.y, Math.max(0, page.height - height)));
  } else if (
    opts?.useTemplateCoords &&
    ctrl.templateX !== undefined &&
    ctrl.templateY !== undefined
  ) {
    x = Math.max(0, Math.min(ctrl.templateX, Math.max(0, page.width - width)));
    y = Math.max(0, Math.min(ctrl.templateY, Math.max(0, page.height - height)));
  } else {
    const pos = findNextPlacement(page, width, height);
    x = pos.x;
    y = pos.y;
  }

  return {
    instanceId: createUuid(),
    sourceId: ctrl.id,
    name: nextUniqueNameOnCanvas(ctrl.name),
    label: ctrl.label,
    kind: ctrl.kind,
    x,
    y,
    width,
    height,
    defaultValue: ctrl.defaultValue,
    required: ctrl.required,
    readOnly: ctrl.readOnly,
    maxLength: ctrl.maxLength,
    fontSize: normalizeControlFontSize(ctrl.fontSize, ctrl.kind, height),
    bold: ctrl.bold,
    align: ctrl.align ?? "LEFT",
    labelPosition: ctrl.labelPosition ?? "NONE",
    labelWidth: ctrl.labelWidth,
    options: ctrl.options ? ctrl.options.map((o) => ({ ...o })) : undefined,
    radioDirection: ctrl.radioDirection,
    placeholder: ctrl.placeholder,
    borderWidth: ctrl.borderWidth,
    blockTexts: ctrl.blockTexts ? ctrl.blockTexts.map((t) => ({ ...t })) : undefined,
    blockFields: ctrl.blockFields ? ctrl.blockFields.map((f) => ({ ...f })) : undefined,
  };
}

function createCanvasInstanceFromPreset(
  preset: PresetControlDefinition,
  page: CanvasPage,
  opts?: { x?: number; y?: number },
): CanvasControl {
  const width = Math.min(preset.width, page.width);
  const height = Math.min(preset.height, page.height);
  const pos =
    opts?.x !== undefined && opts?.y !== undefined
      ? {
          x: Math.max(0, Math.min(opts.x, Math.max(0, page.width - width))),
          y: Math.max(0, Math.min(opts.y, Math.max(0, page.height - height))),
        }
      : findNextPlacement(page, width, height);

  return {
    instanceId: createUuid(),
    name: nextUniqueNameOnCanvas(preset.name),
    label: preset.label,
    kind: preset.kind,
    x: pos.x,
    y: pos.y,
    width,
    height,
    defaultValue: preset.defaultValue,
    required: preset.required,
    readOnly: preset.readOnly,
    maxLength: preset.maxLength,
    fontSize: preset.fontSize ?? 10.5,
    bold: preset.bold,
    align: preset.align ?? "LEFT",
    labelPosition: preset.labelPosition ?? "NONE",
    labelWidth: preset.labelWidth,
    options: preset.options ? preset.options.map((o) => ({ ...o })) : undefined,
    radioDirection: preset.radioDirection,
    placeholder: preset.placeholder,
  };
}

function addSavedControlToCanvas(ctrl: SavedControl, opts?: { x?: number; y?: number }) {
  const page = currentPage.value;
  const instance = createCanvasInstanceFromSaved(ctrl, page, opts);
  page.items.push(instance);
  selectedInstanceId.value = instance.instanceId;
}

function addPresetToCanvas(preset: PresetControlDefinition, opts?: { x?: number; y?: number }) {
  const page = currentPage.value;
  const instance = createCanvasInstanceFromPreset(preset, page, opts);
  page.items.push(instance);
  selectedInstanceId.value = instance.instanceId;
}

function applyAllFolderControlsToCanvas() {
  if (folderControls.value.length === 0) return;
  const page = currentPage.value;
  for (const ctrl of folderControls.value) {
    const instance = createCanvasInstanceFromSaved(ctrl, page, { useTemplateCoords: true });
    page.items.push(instance);
  }
  selectedInstanceId.value = page.items[page.items.length - 1]?.instanceId ?? null;
  toast.success(`已将文件夹中的 ${folderControls.value.length} 个控件铺入当前页。`);
}

async function savePresetToFolder(preset: PresetControlDefinition) {
  if (!activeFolderId.value) return;
  try {
    await saveControl({
      folderId: activeFolderId.value,
      name: preset.name,
      label: preset.label,
      kind: preset.kind,
      width: preset.width,
      height: preset.height,
      defaultValue: preset.defaultValue,
      required: preset.required,
      readOnly: preset.readOnly,
      maxLength: preset.maxLength,
      fontSize: preset.fontSize,
      bold: preset.bold,
      align: preset.align,
      labelPosition: preset.labelPosition,
      labelWidth: preset.labelWidth,
      options: preset.options?.map((o) => ({ ...o })),
      radioDirection: preset.radioDirection,
      placeholder: preset.placeholder,
      sourceTemplate: "预设控件库",
    });
    await refreshLibrary(activeFolderId.value);
    toast.success(`已收藏「${preset.title}」到「${activeFolder.value?.name ?? ""}」。`);
  } catch (err: unknown) {
    toast.error(err instanceof Error ? err.message : "收藏控件失败。");
  }
}

async function saveCanvasItemToFolder(item: CanvasControl) {
  if (!activeFolderId.value) return;
  try {
    await saveControl({
      folderId: activeFolderId.value,
      name: item.name,
      label: item.label || item.name,
      kind: item.kind,
      width: item.width,
      height: item.height,
      templateX: item.x,
      templateY: item.y,
      templatePage: currentPageIndex.value + 1,
      defaultValue: item.defaultValue,
      required: item.required,
      readOnly: item.readOnly,
      maxLength: item.maxLength,
      fontSize: item.fontSize,
      bold: item.bold,
      align: item.align,
      labelPosition: item.labelPosition,
      labelWidth: item.labelWidth,
      options: item.options?.map((o) => ({ ...o })),
      radioDirection: item.radioDirection,
      placeholder: item.placeholder,
      borderWidth: item.borderWidth,
      blockTexts: item.blockTexts?.map((t) => ({ ...t })),
      blockFields: item.blockFields?.map((f) => ({ ...f })),
      sourceTemplate: "画布自定义",
    });
    await refreshLibrary(activeFolderId.value);
    toast.success(`已存入「${activeFolder.value?.name ?? ""}」项目库。`);
  } catch (err: unknown) {
    toast.error(err instanceof Error ? err.message : "保存控件失败。");
  }
}

async function removeSavedControl(ctrl: SavedControl) {
  try {
    await deleteControl(ctrl.id);
    await refreshLibrary(activeFolderId.value);
    toast.info(`已删除控件「${ctrl.label}」。`);
  } catch (err: unknown) {
    toast.error(err instanceof Error ? err.message : "删除控件失败。");
  }
}

function handleDragStart(event: DragEvent, kind: "saved" | "preset", key: string) {
  if (!event.dataTransfer) return;
  event.dataTransfer.setData("application/x-zpdf-control", JSON.stringify({ kind, key }));
  event.dataTransfer.effectAllowed = "copy";
}

function handleCanvasDrop(payload: {
  kind: "saved" | "preset";
  key: string;
  x: number;
  y: number;
}) {
  if (payload.kind === "saved") {
    const found = folderControls.value.find((c) => c.id === payload.key);
    if (found) {
      addSavedControlToCanvas(found, {
        x: Math.max(0, payload.x - found.width / 2),
        y: Math.max(0, payload.y - found.height / 2),
      });
    }
  } else {
    const preset = PRESET_CONTROLS.find((p) => p.key === payload.key);
    if (preset) {
      addPresetToCanvas(preset, {
        x: Math.max(0, payload.x - preset.width / 2),
        y: Math.max(0, payload.y - preset.height / 2),
      });
    }
  }
}

function updateCanvasItem(instanceId: string, patch: Partial<CanvasControl>) {
  const target = currentPage.value.items.find((i) => i.instanceId === instanceId);
  if (!target) return;
  Object.assign(target, patch);
}

function duplicateCanvasItem(instanceId: string) {
  const page = currentPage.value;
  const source = page.items.find((i) => i.instanceId === instanceId);
  if (!source) return;
  const copy: CanvasControl = {
    ...JSON.parse(JSON.stringify(source)),
    instanceId: createUuid(),
    name: nextUniqueNameOnCanvas(source.name),
    x: Math.min(source.x + 16, Math.max(0, page.width - source.width)),
    y: Math.min(source.y + 16, Math.max(0, page.height - source.height)),
  };
  page.items.push(copy);
  selectedInstanceId.value = copy.instanceId;
}

function removeCanvasItem(instanceId: string) {
  const page = currentPage.value;
  page.items = page.items.filter((i) => i.instanceId !== instanceId);
  if (selectedInstanceId.value === instanceId) {
    selectedInstanceId.value = null;
  }
}

function changePagePreset(presetId: string) {
  const preset = PAGE_PRESETS.find((p) => p.id === presetId);
  if (!preset) return;
  const page = currentPage.value;
  const isLandscape = page.width > page.height;
  page.width = isLandscape ? preset.height : preset.width;
  page.height = isLandscape ? preset.width : preset.height;
}

function toggleOrientation() {
  const page = currentPage.value;
  const w = page.width;
  page.width = page.height;
  page.height = w;
}

function addPage() {
  const cur = currentPage.value;
  pages.value.push({
    id: createUuid(),
    width: cur.width,
    height: cur.height,
    items: [],
  });
  currentPageIndex.value = pages.value.length - 1;
  selectedInstanceId.value = null;
}

function removeCurrentPage() {
  if (pages.value.length <= 1) return;
  pages.value.splice(currentPageIndex.value, 1);
  if (currentPageIndex.value < pageBackgroundUrls.value.length) {
    const removed = pageBackgroundUrls.value.splice(currentPageIndex.value, 1);
    revokeBackgroundUrls(removed);
  }
  currentPageIndex.value = Math.max(0, currentPageIndex.value - 1);
  selectedInstanceId.value = null;
}

function requestClearCanvas() {
  if (totalCanvasControls.value === 0 && !hasAnyBackground.value) return;
  confirmDialog.value = {
    title: "清空画布上的全部控件与底图？",
    description: "仅清除当前画布排版与内存底图，不会删除您保存在项目文件夹中的控件。",
    confirmText: "清空画布",
    accept: () => {
      clearBackgrounds();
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
  };
}

async function handleExportPdf() {
  if (busyExporting.value) return;
  if (totalCanvasControls.value === 0) {
    toast.info("请先向画布中添加至少一个控件。");
    return;
  }
  busyExporting.value = true;
  try {
    const result = await exportComposedPdf({
      filename: exportFilename.value.trim() || "composed-form.pdf",
      pages: pages.value.map((page) => ({
        width: page.width,
        height: page.height,
        items: page.items.map(({ instanceId: _id, sourceId: _src, ...rest }) => rest),
      })),
    });
    triggerPdfDownload(result.bytes, result.filename);
    toast.success(`已导出 ${result.pageCount} 页 PDF（${result.filename}）。`);
  } catch (err: unknown) {
    toast.error(err instanceof Error ? err.message : "导出 PDF 失败。");
  } finally {
    busyExporting.value = false;
  }
}

function closeConfirm(accept: boolean) {
  const pending = confirmDialog.value;
  confirmDialog.value = undefined;
  if (accept) pending?.accept();
}
</script>

<template>
  <div
    class="composer-shell relative flex h-full w-full flex-col bg-background text-foreground"
    v-on="dropHandlers"
  >
    <!-- 拖拽导入遮罩 -->
    <div
      v-if="dragging"
      class="apple-frosted pointer-events-none absolute inset-0 z-30 flex flex-col items-center justify-center p-6"
      aria-hidden="true"
    >
      <div
        class="flex flex-col items-center gap-3 rounded-lg border-2 border-dashed border-primary bg-card/95 px-10 py-8 text-center"
      >
        <div class="flex size-12 items-center justify-center rounded-full bg-primary/10">
          <Upload class="size-6 text-primary" />
        </div>
        <p class="text-[17px] font-semibold tracking-[-0.018em] text-foreground">
          松开鼠标以解析 PDF 模板并拆分控件
        </p>
        <p class="text-[13px] text-muted-foreground">
          支持标准 AcroForm、XFA 表单、表格/下划线排版及扫描件底图对照（上限 25 MiB）
        </p>
      </div>
    </div>

    <input
      ref="templateFileInput"
      type="file"
      accept="application/pdf,.pdf"
      class="sr-only"
      @change="onTemplateFileSelected"
    />

    <!-- 顶部操作栏 -->
    <header
      class="apple-frosted relative flex shrink-0 flex-wrap items-center justify-between gap-2.5 border-b border-foreground/[0.08] py-2.5 pr-14 pl-4 sm:pr-16"
    >
      <div class="flex min-w-0 flex-wrap items-center gap-2.5">
        <RouterLink
          :to="{ name: 'workbench' }"
          class="inline-flex h-8 items-center gap-1 rounded-sm border border-input bg-card px-2.5 text-[12px] font-medium text-foreground hover:bg-muted"
        >
          <ArrowLeft class="size-3.5" />
          返回工作台
        </RouterLink>
        <div class="flex items-center gap-2">
          <h1 class="text-[16px] font-semibold tracking-[-0.018em] text-foreground">
            表单控件拼装器
          </h1>
          <StatusBadge tone="ok">IndexedDB 复用库</StatusBadge>
        </div>
        <input
          v-model="exportFilename"
          type="text"
          aria-label="导出 PDF 文件名"
          class="h-8 w-44 rounded-sm border border-input bg-card px-2.5 text-[12px] text-foreground focus-visible:outline-2 focus-visible:outline-ring"
        />
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <!-- 纸张 & 页码控制 -->
        <div class="flex items-center gap-1 rounded-sm border border-input bg-card px-1.5 py-0.5">
          <select
            :value="currentPagePresetId"
            aria-label="纸张规格"
            class="h-7 bg-transparent text-[12px] text-foreground outline-none"
            @change="changePagePreset(($event.target as HTMLSelectElement).value)"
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
            @click="toggleOrientation"
          >
            <RotateCw class="size-3.5" />
          </button>
          <span class="mx-0.5 h-4 w-px bg-border" aria-hidden="true" />
          <button
            type="button"
            class="flex size-7 items-center justify-center rounded-xs text-muted-foreground hover:bg-accent disabled:opacity-35"
            :disabled="currentPageIndex === 0"
            aria-label="上一页"
            @click="
              currentPageIndex -= 1;
              selectedInstanceId = null;
            "
          >
            <ChevronLeft class="size-3.5" />
          </button>
          <span class="px-1 text-[12px] tabular-nums text-foreground">
            {{ currentPageIndex + 1 }} / {{ pages.length }}
          </span>
          <button
            type="button"
            class="flex size-7 items-center justify-center rounded-xs text-muted-foreground hover:bg-accent disabled:opacity-35"
            :disabled="currentPageIndex >= pages.length - 1"
            aria-label="下一页"
            @click="
              currentPageIndex += 1;
              selectedInstanceId = null;
            "
          >
            <ChevronRight class="size-3.5" />
          </button>
          <button
            type="button"
            class="flex size-7 items-center justify-center rounded-xs text-primary hover:bg-primary/10"
            title="新增一页"
            aria-label="新增一页"
            @click="addPage"
          >
            <FilePlus2 class="size-3.5" />
          </button>
          <button
            v-if="pages.length > 1"
            type="button"
            class="flex size-7 items-center justify-center rounded-xs text-destructive hover:bg-destructive/10"
            title="删除当前页"
            aria-label="删除当前页"
            @click="removeCurrentPage"
          >
            <Trash2 class="size-3.5" />
          </button>
        </div>

        <!-- 缩放与网格 -->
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
            @click="snapToGrid = !snapToGrid"
          >
            <Grid class="size-3.5" />
            网格
          </button>
        </div>

        <!-- 参考底图控制 -->
        <div
          v-if="hasAnyBackground"
          class="flex items-center gap-1 rounded-sm border border-input bg-card px-1.5 py-0.5"
        >
          <button
            type="button"
            class="flex h-7 items-center gap-1 rounded-xs px-2 text-[12px] text-foreground hover:bg-accent"
            @click="showBackground = !showBackground"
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
            @click="clearBackgrounds"
          >
            <Trash2 class="size-3.5" />
          </button>
        </div>

        <Button type="button" variant="outline" size="sm" @click="openCreateFolder">
          <FolderPlus class="size-3.5" />
          新建项目文件夹
        </Button>

        <Button
          type="button"
          variant="secondary"
          size="sm"
          :disabled="busyParsing || busyExporting"
          @click="triggerImportPick"
        >
          <FileUp class="size-3.5" />
          {{ busyParsing ? "正在拆分…" : "导入模板" }}
        </Button>

        <Button
          type="button"
          variant="ghost"
          size="sm"
          :disabled="(totalCanvasControls === 0 && !hasAnyBackground) || busyExporting"
          @click="requestClearCanvas"
        >
          清空
        </Button>

        <Button
          type="button"
          variant="default"
          size="sm"
          :disabled="totalCanvasControls === 0 || busyExporting"
          @click="handleExportPdf"
        >
          <Download class="size-3.5" />
          {{ busyExporting ? "正在生成…" : `导出 PDF (${totalCanvasControls})` }}
        </Button>
      </div>

      <div class="absolute top-2.5 right-4 sm:right-5">
        <ThemeToggle />
      </div>
    </header>

    <!-- 三栏设计工作区 -->
    <div class="flex min-h-0 flex-1 max-[1100px]:flex-col max-[1100px]:overflow-y-auto">
      <!-- 左侧：项目文件夹控件库 + 预设控件库 -->
      <aside
        class="flex min-h-0 w-[19.5rem] shrink-0 flex-col border-r border-border bg-card max-[1100px]:w-full max-[1100px]:border-r-0 max-[1100px]:border-b"
      >
        <Tabs
          :model-value="libraryTab"
          class="flex min-h-0 flex-1 flex-col"
          @update:model-value="libraryTab = String($event)"
        >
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
                class="pointer-events-none absolute top-2 left-2.5 size-3.5 text-muted-foreground"
              />
              <input
                v-model="searchKeyword"
                type="search"
                placeholder="筛选控件名称或字段…"
                aria-label="筛选控件"
                class="h-7.5 w-full rounded-sm border border-input bg-background pr-2.5 pl-8 text-[12px] focus-visible:outline-2 focus-visible:outline-ring"
              />
            </div>
          </div>

          <!-- 项目文件夹与拆分复用控件 -->
          <TabsContent value="project" class="flex min-h-0 flex-1 flex-col">
            <!-- 文件夹列表 -->
            <div class="shrink-0 border-b border-foreground/[0.06] bg-secondary/50 p-3 space-y-2">
              <div class="flex items-center justify-between">
                <span
                  class="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground"
                >
                  项目文件夹 ({{ folders.length }})
                </span>
                <button
                  type="button"
                  class="inline-flex items-center gap-1 text-[11px] font-medium text-primary hover:underline"
                  @click="openCreateFolder"
                >
                  <Plus class="size-3" />
                  新建
                </button>
              </div>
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
                    @click="activeFolderId = folder.id"
                  >
                    <span class="truncate">{{ folder.name }}</span>
                    <span class="shrink-0 text-[11px] tabular-nums text-muted-foreground">
                      {{ folderCounts[folder.id] ?? 0 }}
                    </span>
                  </button>
                  <div
                    class="flex shrink-0 items-center gap-0.5 opacity-0 group-hover:opacity-100 focus-within:opacity-100"
                  >
                    <button
                      type="button"
                      class="flex size-5 items-center justify-center rounded hover:bg-foreground/[0.06]"
                      title="重命名文件夹"
                      aria-label="重命名文件夹"
                      @click="openRenameFolder(folder)"
                    >
                      <Pencil class="size-3" />
                    </button>
                    <button
                      v-if="folders.length > 1"
                      type="button"
                      class="flex size-5 items-center justify-center rounded text-destructive hover:bg-destructive/10"
                      title="删除文件夹"
                      aria-label="删除文件夹"
                      @click="requestDeleteFolder(folder)"
                    >
                      <Trash2 class="size-3" />
                    </button>
                  </div>
                </div>
              </div>
            </div>

            <!-- 控件卡片 -->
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
                  @click="applyAllFolderControlsToCanvas"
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
                    @click="triggerImportPick"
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
                        <span
                          :class="[
                            'inline-flex shrink-0 items-center rounded border px-1.5 py-0.5 text-[10px] font-medium',
                            CONTROL_KIND_META[ctrl.kind].badgeClass,
                          ]"
                        >
                          {{ CONTROL_KIND_META[ctrl.kind].shortLabel }}
                        </span>
                        <span class="truncate text-[12px] font-medium text-foreground">
                          {{ ctrl.label }}
                        </span>
                      </div>
                      <p class="mt-1 truncate font-mono text-[10px] text-muted-foreground">
                        {{ ctrl.name }} · {{ Math.round(ctrl.width) }}×{{ Math.round(ctrl.height) }}
                        pt
                      </p>
                      <p
                        v-if="ctrl.sourceTemplate"
                        class="truncate text-[10px] text-muted-foreground"
                      >
                        来源: {{ ctrl.sourceTemplate }}
                      </p>
                    </div>
                    <div class="flex shrink-0 items-center gap-1">
                      <Button
                        type="button"
                        variant="secondary"
                        size="xs"
                        title="添加到当前画布"
                        @click="addSavedControlToCanvas(ctrl)"
                      >
                        <Plus class="size-3" />
                        添加
                      </Button>
                      <button
                        type="button"
                        class="flex size-6 items-center justify-center rounded text-muted-foreground opacity-0 group-hover:opacity-100 hover:bg-destructive/10 hover:text-destructive focus:opacity-100"
                        title="从文件夹移除"
                        aria-label="从文件夹移除控件"
                        @click="removeSavedControl(ctrl)"
                      >
                        <Trash2 class="size-3" />
                      </button>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </TabsContent>

          <!-- 预设常用 PDF 控件 -->
          <TabsContent value="preset" class="min-h-0 flex-1 overflow-y-auto p-3 space-y-2">
            <p class="px-0.5 text-[11px] text-muted-foreground">
              点击「添加」或直接拖拽控件到中间画布上进行可视化排布。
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
                    <span
                      :class="[
                        'inline-flex shrink-0 items-center rounded border px-1.5 py-0.5 text-[10px] font-medium',
                        CONTROL_KIND_META[preset.kind].badgeClass,
                      ]"
                    >
                      {{ CONTROL_KIND_META[preset.kind].shortLabel }}
                    </span>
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
                    @click="addPresetToCanvas(preset)"
                  >
                    <Plus class="size-3" />
                    添加
                  </Button>
                  <button
                    type="button"
                    class="text-[10px] text-primary hover:underline"
                    @click="savePresetToFolder(preset)"
                  >
                    存入项目库
                  </button>
                </div>
              </div>
            </div>
          </TabsContent>
        </Tabs>
      </aside>

      <!-- 中间：可视化拼装画布 -->
      <ComposerCanvas
        :page-width="currentPage.width"
        :page-height="currentPage.height"
        :zoom="zoom"
        :snap-to-grid="snapToGrid"
        :items="currentPage.items"
        :selected-id="selectedInstanceId"
        :background-url="currentBackgroundUrl"
        :show-background="showBackground"
        @select="selectedInstanceId = $event"
        @update-item="updateCanvasItem"
        @delete-item="removeCanvasItem"
        @drop-library-item="handleCanvasDrop"
      />

      <!-- 右侧：控件属性编辑与图层 -->
      <ControlInspector
        :item="selectedControl"
        :page-items="currentPage.items"
        :page-width="currentPage.width"
        :page-height="currentPage.height"
        :active-folder-name="activeFolder?.name ?? '默认项目'"
        @select="selectedInstanceId = $event"
        @update="updateCanvasItem"
        @duplicate="duplicateCanvasItem"
        @save-to-folder="saveCanvasItemToFolder"
        @remove="removeCanvasItem"
      />
    </div>

    <!-- 新建/重命名项目文件夹弹窗 -->
    <FolderDialog
      :open="folderDialog.open"
      :mode="folderDialog.mode"
      :initial-name="folderDialog.initialName"
      :initial-description="folderDialog.initialDescription"
      @close="folderDialog.open = false"
      @submit="handleFolderSubmit"
    />

    <!-- 导入 PDF 模板并拆分控件弹窗 -->
    <ImportTemplateDialog
      :open="importDialogOpen"
      :template="parsedTemplate"
      :folders="folders"
      :active-folder-id="activeFolderId"
      :parse-mode="parseMode"
      :reparsing="reparsingMode"
      @close="importDialogOpen = false"
      @create-folder="handleInlineCreateFolder"
      @use-background-only="handleImportUseBackgroundOnly"
      @change-mode="handleChangeParseMode"
      @save="handleImportSave"
    />

    <!-- 确认弹窗（删除文件夹 / 清空画布） -->
    <AlertDialog
      :open="Boolean(confirmDialog)"
      @update:open="
        (open) => {
          if (!open) closeConfirm(false);
        }
      "
    >
      <AlertDialogContent>
        <div class="space-y-2">
          <AlertDialogTitle class="text-[17px] font-semibold tracking-[-0.018em] text-foreground">
            {{ confirmDialog?.title }}
          </AlertDialogTitle>
          <AlertDialogDescription class="text-[14px] leading-relaxed text-muted-foreground">
            {{ confirmDialog?.description }}
          </AlertDialogDescription>
        </div>
        <div class="flex justify-end gap-2.5">
          <AlertDialogCancel as-child>
            <Button type="button" variant="outline" size="sm">取消</Button>
          </AlertDialogCancel>
          <Button type="button" variant="destructive" size="sm" @click="closeConfirm(true)">
            {{ confirmDialog?.confirmText || "确认" }}
          </Button>
        </div>
      </AlertDialogContent>
    </AlertDialog>
  </div>
</template>
