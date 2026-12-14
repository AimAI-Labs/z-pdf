import { computed, shallowRef, watch, type Ref } from "vue";
import { toast } from "@/components/ui/toast";
import { encodePdf } from "@/features/base64/pdfBase64";
import { useClipboardCopy } from "@/lib/clipboard";
import { triggerPdfDownload } from "@/lib/download";
import { formatBytes } from "@/lib/format";
import {
  inspectPdf,
  inspectPdfLayers,
  type InspectResult,
  type PdfLayersResult,
  type PdfOcgLayer,
  type PdfRevisionLayer,
} from "../api";
import { useSnapshotResource } from "./useSnapshotResource";
import type { PdfSnapshot } from "./useWorkbenchSnapshot";

export interface UsePdfLayersOptions {
  currentSnapshot: Ref<PdfSnapshot | undefined>;
  panelActive: Ref<boolean>;
}

export function usePdfLayers(options: UsePdfLayersOptions) {
  const selection = shallowRef<{ layer: PdfRevisionLayer; snapshot: PdfSnapshot }>();
  const documentOcgVisibility = shallowRef(new Map<string, boolean>());
  const revisionOcgVisibility = shallowRef(new Map<string, boolean>());
  const revisionInspectCache = new Map<string, InspectResult>();
  const { copy } = useClipboardCopy({ errorMessage: "复制 Base64 失败，请改用下载此层。" });

  const {
    data: currentLayers,
    loading: layersLoading,
    error: layersError,
    load: loadLayers,
    retry: retryLayers,
    reset: resetLayersResource,
  } = useSnapshotResource<PdfLayersResult, PdfSnapshot>(
    options.currentSnapshot,
    (snapshot, signal) =>
      inspectPdfLayers(snapshot.bytes, snapshot.filename, signal, snapshot.cacheKey),
    (data) => {
      if (data.cacheHit) {
        toast.info("已读取服务端缓存解析文档修订层。");
      }
    },
  );

  const activeRevisionLayer = computed(() => selection.value?.layer);
  const activeRevision = computed(() => activeRevisionLayer.value?.revision ?? null);
  const revisionTarget = computed(() => selection.value?.snapshot);
  const revisionInspection = useSnapshotResource<InspectResult, PdfSnapshot>(
    revisionTarget,
    (snapshot, signal) =>
      inspectPdf(snapshot.bytes, snapshot.filename, signal, undefined, { recordRecent: false }),
    (data) => {
      const key = revisionTarget.value?.key;
      if (key) revisionInspectCache.set(key, data);
    },
  );
  const revisionSnapshot = computed<PdfSnapshot | undefined>(() => {
    const target = revisionTarget.value;
    if (!target) return undefined;
    const inspected =
      target.inspected ?? revisionInspection.data.value ?? revisionInspectCache.get(target.key);
    return {
      ...target,
      inspected,
      cacheKey: inspected?.cached ? inspected.sha256 : undefined,
    };
  });
  const revisionLayers = useSnapshotResource<PdfLayersResult, PdfSnapshot>(
    revisionSnapshot,
    (snapshot, signal) =>
      inspectPdfLayers(snapshot.bytes, snapshot.filename, signal, snapshot.cacheKey),
  );
  const ocgLayers = computed(
    () => (selection.value ? revisionLayers.data.value : currentLayers.value)?.ocgLayers ?? [],
  );
  const ocgVisibility = computed(() =>
    selection.value ? revisionOcgVisibility.value : documentOcgVisibility.value,
  );

  watch([options.panelActive, () => options.currentSnapshot.value?.key], ([active]) => {
    const snapshot = options.currentSnapshot.value;
    if (active && snapshot?.inspected) void loadLayers(snapshot);
  });

  watch([options.panelActive, () => revisionSnapshot.value?.inspected], ([active]) => {
    const snapshot = revisionSnapshot.value;
    if (active && snapshot?.inspected) void revisionLayers.load(snapshot);
  });

  function resetLayersState(): void {
    selectRevision(null);
    revisionInspectCache.clear();
    resetOcgLayers();
    resetLayersResource();
  }

  function selectRevision(revision: number | null): void {
    if (revision === null) {
      selection.value = undefined;
      revisionInspection.reset();
      revisionLayers.reset();
      return;
    }
    const source = options.currentSnapshot.value;
    const layer = currentLayers.value?.revisions.find((item) => item.revision === revision);
    if (!source || !layer?.extractable || revision === activeRevision.value) return;

    const key = `${source.key}:rev:${layer.revision}`;
    const cachedInspect = revisionInspectCache.get(key);
    const snapshot: PdfSnapshot = {
      key,
      filename: revisionFilename(source, layer),
      bytes: source.bytes.subarray(0, layer.byteEnd),
      pageCount: layer.pageCount,
      kind: "REVISION",
      inspected: cachedInspect,
      cacheKey: cachedInspect?.cached ? cachedInspect.sha256 : undefined,
    };
    selection.value = { layer, snapshot };
    resetOcgLayers();
    revisionInspection.reset();
    revisionLayers.reset();
    if (!cachedInspect) {
      void revisionInspection.load(snapshot);
    }
  }

  function handleRevisionPreviewLoaded(key: string, pageCount: number, dynamicXfa: boolean): void {
    const current = selection.value;
    if (!current || current.snapshot.key !== key) return;
    selection.value = { ...current, snapshot: { ...current.snapshot, pageCount, dynamicXfa } };
  }

  function revisionFilename(source: PdfSnapshot, layer: PdfRevisionLayer): string {
    const base = source.filename.replace(/\.pdf$/i, "") || "document";
    return `${base}-rev${layer.revision}-${layer.kind.toLowerCase()}.pdf`;
  }

  function downloadRevision(layer: PdfRevisionLayer): void {
    const snap = options.currentSnapshot.value;
    if (!snap || !layer.extractable) return;
    triggerPdfDownload(snap.bytes.subarray(0, layer.byteEnd), revisionFilename(snap, layer));
  }

  function copyRevisionBase64(layer: PdfRevisionLayer): void {
    const snap = options.currentSnapshot.value;
    if (!snap || !layer.extractable) return;
    let text: string;
    try {
      text = encodePdf(snap.bytes.subarray(0, layer.byteEnd), false);
    } catch {
      toast.error("无法编码当前层的 Base64。");
      return;
    }
    void copy(
      text,
      undefined,
      `已复制第 ${layer.revision} 层 Base64（${formatBytes(layer.byteEnd)}）。`,
    );
  }

  function isOcgVisible(layer: PdfOcgLayer): boolean {
    const map = ocgVisibility.value;
    if (map.has(layer.id)) return map.get(layer.id) === true;
    const nameKey = `name:${layer.name}`;
    if (map.has(nameKey)) return map.get(nameKey) === true;
    return layer.defaultVisible;
  }

  function toggleOcgLayer(layer: PdfOcgLayer): void {
    if (layer.locked) return;
    const next = new Map(ocgVisibility.value);
    const nextVisible = !isOcgVisible(layer);
    next.set(layer.id, nextVisible);
    next.set(`name:${layer.name}`, nextVisible);
    (selection.value ? revisionOcgVisibility : documentOcgVisibility).value = next;
  }

  function soloOcgLayer(target: PdfOcgLayer): void {
    const layers = ocgLayers.value;
    if (layers.length === 0) return;
    const next = new Map<string, boolean>();
    for (const layer of layers) {
      const visible = layer.id === target.id || (layer.locked && isOcgVisible(layer));
      next.set(layer.id, visible);
      next.set(`name:${layer.name}`, visible);
    }
    (selection.value ? revisionOcgVisibility : documentOcgVisibility).value = next;
  }

  function resetOcgLayers(): void {
    (selection.value ? revisionOcgVisibility : documentOcgVisibility).value = new Map();
  }

  return {
    currentLayers,
    layersLoading,
    layersError,
    activeRevision,
    activeRevisionLayer,
    revisionSnapshot,
    revisionInspectLoading: revisionInspection.loading,
    revisionInspectError: revisionInspection.error,
    retryRevisionInspect: revisionInspection.retry,
    handleRevisionPreviewLoaded,
    ocgLayers,
    ocgVisibility,
    ocgError: revisionLayers.error,
    retryOcg: revisionLayers.retry,
    retryLayers,
    resetLayersState,
    selectRevision,
    downloadRevision,
    copyRevisionBase64,
    toggleOcgLayer,
    soloOcgLayer,
    resetOcgLayers,
  };
}
