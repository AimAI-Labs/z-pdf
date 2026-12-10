import { computed, ref, shallowRef, type Ref } from "vue";
import { toast } from "@/components/ui/toast";
import { triggerPdfDownload } from "@/lib/download";
import {
  editPdfXfaTemplate,
  errorText,
  inspectPdfXfa,
  type BinaryPdfResult,
  type Health,
  type InspectResult,
  type PdfStreamResult,
  type PdfXfaResult,
  type StreamHighlight,
  type XfaBindingChange,
  type XfaEntry,
  type XfaTemplateField,
} from "../api";
import { findStaticXfaField, type XfaPageField } from "../xfaLocate";
import { useSnapshotResource } from "./useSnapshotResource";
import type { PdfSnapshot } from "./useWorkbenchSnapshot";

export interface XfaPreviewLocator {
  locateXfaField: (
    entry: XfaEntry,
    snapshotKey: string,
    isCurrent: () => boolean,
  ) => Promise<XfaPageField | undefined>;
  locateXfaTemplateField: (
    target: { somPath: string; name: string },
    snapshotKey: string,
    isCurrent: () => boolean,
  ) => Promise<XfaPageField | undefined>;
}

export interface UseXfaWorkspaceOptions {
  currentSnapshot: Ref<PdfSnapshot | undefined>;
  readOnly: Ref<boolean>;
  inspected: Ref<InspectResult | undefined>;
  dynamicXfa: Ref<boolean>;
  isXfaDocument: Ref<boolean>;
  health: Ref<Health | undefined>;
  base64Open: Ref<boolean>;
  tab: Ref<string>;
  page: Ref<number>;
  busy: Ref<boolean>;
  inspecting: Ref<boolean>;
  lifetimeSignal: AbortSignal;
  stream: {
    data: Ref<PdfStreamResult | undefined>;
    loading: Ref<boolean>;
    error: Ref<string>;
    load: (snapshot: PdfSnapshot, force?: boolean) => Promise<void>;
    bumpScrollToken: () => void;
  };
  getPreviewLocator: () => XfaPreviewLocator | null | undefined;
  commitBinaryResult: (result: BinaryPdfResult, kind: "EDITED") => Promise<PdfSnapshot | undefined>;
}

export function useXfaWorkspace(options: UseXfaWorkspaceOptions) {
  const xfaBindingDraft = ref(new Map<string, XfaBindingChange>());
  const selectedTemplateNodePath = ref<string | null>(null);
  const locatingXfaPath = ref<string>();
  const locatedXfa = shallowRef<{
    path: string;
    page: number;
    field?: XfaPageField & { token: number };
    highlight?: StreamHighlight;
  }>();
  let xfaLocateToken = 0;

  const {
    data: currentXfa,
    loading: xfaLoading,
    error: xfaError,
    load: loadXfa,
    retry: retryXfa,
    reset: resetXfaResource,
  } = useSnapshotResource<PdfXfaResult, PdfSnapshot>(
    options.currentSnapshot,
    (snapshot, signal) =>
      inspectPdfXfa(snapshot.bytes, snapshot.filename, signal, snapshot.cacheKey),
    (data, meta) => {
      if (data.cacheHit && meta.force) {
        toast.info("已读取服务端缓存解析 XFA 数据，未重复上传 PDF。");
      }
    },
  );

  const xfaActive = computed(
    () =>
      !options.base64Open.value && options.tab.value === "fields" && options.isXfaDocument.value,
  );

  const canEditXfaTemplate = computed(() =>
    Boolean(
      !options.readOnly.value &&
      options.health.value?.features.writeEnabled &&
      options.inspected.value &&
      !options.inspected.value.hasSignature &&
      currentXfa.value?.templateEditable,
    ),
  );

  const xfaEditDisabledReason = computed(() => {
    if (options.readOnly.value) return "修订层预览为只读。";
    if (!options.health.value?.features.writeEnabled) {
      return "当前环境已关闭写入，仅支持查看绑定与导出未修改的原模板。";
    }
    if (options.inspected.value?.hasSignature) {
      return "文档包含数字签名，XFA 模板绑定为只读。";
    }
    if (currentXfa.value && !currentXfa.value.templateEditable) {
      return "当前 XFA 模板分包不完整或无法直接写回，仅支持查看。";
    }
    return "";
  });

  function resetXfaLocation(): void {
    selectedTemplateNodePath.value = null;
    xfaLocateToken += 1;
    locatingXfaPath.value = undefined;
    locatedXfa.value = undefined;
    resetXfaResource();
  }

  function resetXfaState(): void {
    xfaBindingDraft.value.clear();
    resetXfaLocation();
  }

  async function locateTarget(
    targetKey: string,
    emptyMessage: string,
    findDynamic: (
      locator: XfaPreviewLocator,
      snapshotKey: string,
      isCurrent: () => boolean,
    ) => Promise<XfaPageField | undefined>,
    staticEntry: XfaEntry,
  ): Promise<void> {
    const snapshot = options.currentSnapshot.value;
    if (!snapshot || !targetKey || locatingXfaPath.value === targetKey) return;
    const token = ++xfaLocateToken;
    locatingXfaPath.value = targetKey;
    locatedXfa.value = undefined;
    const isCurrent = () =>
      token === xfaLocateToken &&
      options.currentSnapshot.value?.key === snapshot.key &&
      xfaActive.value &&
      !options.lifetimeSignal.aborted;

    try {
      let field: XfaPageField | undefined;
      let highlight: StreamHighlight | undefined;
      if (options.dynamicXfa.value) {
        const locator = options.getPreviewLocator();
        if (locator) {
          field = await findDynamic(locator, snapshot.key, isCurrent);
        }
      } else {
        if (!options.stream.data.value) {
          await options.stream.load(snapshot, options.stream.loading.value);
        }
        if (!isCurrent()) return;
        if (!options.stream.data.value && options.stream.error.value) {
          toast.error("读取页面数据流失败，请重试。");
          return;
        }
        highlight = findStaticXfaField(
          options.stream.data.value?.pages ?? [],
          staticEntry,
          currentXfa.value,
        );
      }
      if (!isCurrent()) return;
      const targetPage = field?.pageNumber ?? highlight?.pageNumber;
      if (!targetPage) {
        toast.info(emptyMessage);
        return;
      }
      locatedXfa.value = {
        path: targetKey,
        page: targetPage,
        highlight,
        field: field && { ...field, token },
      };
      options.page.value = targetPage;
      if (highlight) options.stream.bumpScrollToken();
    } catch {
      if (isCurrent()) toast.error("读取页面位置失败，请重试。");
    } finally {
      if (token === xfaLocateToken) locatingXfaPath.value = undefined;
    }
  }

  function locateXfa(entry: XfaEntry): Promise<void> {
    return locateTarget(
      entry.path,
      "页面中没有可唯一定位的对应控件或文字。",
      (locator, snapshotKey, isCurrent) => locator.locateXfaField(entry, snapshotKey, isCurrent),
      entry,
    );
  }

  function locateTemplateField(fieldItem: XfaTemplateField): Promise<void> {
    const targetKey = fieldItem.somPath || fieldItem.name;
    return locateTarget(
      targetKey,
      "页面中没有可定位的对应控件。",
      (locator, snapshotKey, isCurrent) =>
        locator.locateXfaTemplateField(
          { somPath: fieldItem.somPath, name: fieldItem.name },
          snapshotKey,
          isCurrent,
        ),
      {
        path: targetKey,
        name: fieldItem.name,
        value: fieldItem.defaultValue ?? "",
      },
    );
  }

  function handleCanvasXfaSelect(payload: {
    pageNumber: number;
    elementId: string;
    name: string;
    somPath: string;
  }): void {
    const fields = currentXfa.value?.templateFields ?? [];
    if (fields.length === 0) return;

    const targetSom = payload.somPath.toLowerCase();
    const targetName = payload.name.toLowerCase();
    let matched: XfaTemplateField | undefined;

    if (targetSom) {
      matched =
        fields.find((f) => f.somPath.toLowerCase() === targetSom) ??
        fields.find((f) => {
          const s = f.somPath.toLowerCase();
          return s.endsWith(`.${targetSom}`) || targetSom.endsWith(`.${s}`);
        });
    }
    if (!matched && targetName) {
      matched = fields.find((f) => f.name.toLowerCase() === targetName);
    }
    if (!matched) {
      toast.info(
        `未在模板结构中匹配到字段 ${payload.name || payload.somPath || payload.elementId}。`,
      );
      return;
    }

    options.tab.value = "fields";
    selectedTemplateNodePath.value = matched.nodePath;
    locatedXfa.value = {
      path: matched.somPath || matched.name,
      page: payload.pageNumber,
      field: {
        pageNumber: payload.pageNumber,
        elementId: payload.elementId,
        token: ++xfaLocateToken,
      },
    };
  }

  function updateXfaBinding(nodePath: string, change: XfaBindingChange | undefined): void {
    if (options.readOnly.value) return;
    if (!change) xfaBindingDraft.value.delete(nodePath);
    else xfaBindingDraft.value.set(nodePath, change);
  }

  function resetXfaBindings(): void {
    if (!options.readOnly.value) xfaBindingDraft.value.clear();
  }

  function templateExportFilename(original: string): string {
    const base = original.replace(/\.pdf$/i, "") || "document";
    return base.endsWith("-template") ? `${base}.pdf` : `${base}-template.pdf`;
  }

  async function applyXfaTemplateBindings(exportAfter: boolean): Promise<void> {
    const snapshot = options.currentSnapshot.value;
    if (!snapshot || options.busy.value || options.inspecting.value) return;

    if (options.readOnly.value || xfaBindingDraft.value.size === 0) {
      if (exportAfter) {
        triggerPdfDownload(snapshot.bytes, templateExportFilename(snapshot.filename));
        toast.success("已导出当前 XFA PDF 模板。");
      }
      return;
    }

    if (!canEditXfaTemplate.value) return;
    const changes = [...xfaBindingDraft.value.values()];
    for (const item of changes) {
      if (item.bindMatch === "dataRef" && !item.bindRef?.trim()) {
        toast.error(`字段「${item.name || item.expectedName}」在数据引用模式下必须填写绑定路径。`);
        return;
      }
      if (item.name && /[.[\]\s]/.test(item.name)) {
        toast.error(`字段名称「${item.name}」不能包含句点、方括号或空白字符。`);
        return;
      }
    }

    options.busy.value = true;
    try {
      const edited = await editPdfXfaTemplate(
        snapshot.bytes,
        snapshot.filename,
        changes,
        options.lifetimeSignal,
        snapshot.cacheKey,
      );
      if (options.lifetimeSignal.aborted) return;
      const nextSnapshot = await options.commitBinaryResult(edited, "EDITED");
      if (!nextSnapshot) return;
      void loadXfa(nextSnapshot, true);
      const hitSuffix = edited.cacheHit || nextSnapshot.cacheHit ? "（已读取服务端缓存）" : "";
      if (exportAfter) {
        triggerPdfDownload(edited.bytes, edited.filename);
        toast.success(`模板绑定已更新并导出新 PDF 模板${hitSuffix}。`);
      } else {
        toast.success(`XFA 模板绑定已更新，可在右侧继续查看或导出${hitSuffix}。`);
      }
    } catch (failure) {
      if (!options.lifetimeSignal.aborted) {
        toast.error(errorText(failure));
      }
    } finally {
      options.busy.value = false;
    }
  }

  return {
    xfaBindingDraft,
    selectedTemplateNodePath,
    locatingXfaPath,
    locatedXfa,
    currentXfa,
    xfaLoading,
    xfaError,
    xfaActive,
    canEditXfaTemplate,
    xfaEditDisabledReason,
    loadXfa,
    retryXfa,
    resetXfaLocation,
    resetXfaState,
    locateXfa,
    locateTemplateField,
    handleCanvasXfaSelect,
    updateXfaBinding,
    resetXfaBindings,
    applyXfaTemplateBindings,
  };
}
