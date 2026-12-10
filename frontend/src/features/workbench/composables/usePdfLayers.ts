import { computed, ref, shallowRef, type Ref } from "vue";
import { toast } from "@/components/ui/toast";
import { triggerPdfDownload } from "@/lib/download";
import {
  inspectPdfLayers,
  type PdfLayersResult,
  type PdfOcgLayer,
  type PdfRevisionLayer,
} from "../api";
import { useSnapshotResource } from "./useSnapshotResource";
import type { PdfSnapshot } from "./useWorkbenchSnapshot";

export interface UsePdfLayersOptions {
  currentSnapshot: Ref<PdfSnapshot | undefined>;
}

export function usePdfLayers(options: UsePdfLayersOptions) {
  const activeRevision = ref<number | null>(null);
  const ocgVisibility = shallowRef<Map<string, boolean>>(new Map());

  const {
    data: currentLayers,
    loading: layersLoading,
    error: layersError,
    load: loadLayers,
    retry: retryLayers,
    cancel: cancelLayersRequest,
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

  const activeRevisionLayer = computed<PdfRevisionLayer | undefined>(() => {
    if (activeRevision.value === null) return undefined;
    return currentLayers.value?.revisions.find((item) => item.revision === activeRevision.value);
  });

  const previewBytes = computed<Uint8Array | undefined>(() => {
    const snap = options.currentSnapshot.value;
    if (!snap) return undefined;
    const layer = activeRevisionLayer.value;
    if (!layer) return snap.bytes;
    return snap.bytes.slice(0, layer.byteEnd);
  });

  const previewSnapshotKey = computed<string>(() => {
    const snap = options.currentSnapshot.value;
    if (!snap) return "";
    const layer = activeRevisionLayer.value;
    return layer ? `${snap.key}:rev:${layer.revision}` : snap.key;
  });

  function resetLayersState(): void {
    activeRevision.value = null;
    ocgVisibility.value = new Map();
    resetLayersResource();
  }

  function selectRevision(revision: number | null): void {
    if (revision === activeRevision.value) {
      activeRevision.value = null;
      return;
    }
    activeRevision.value = revision;
  }

  function downloadRevision(layer: PdfRevisionLayer): void {
    const snap = options.currentSnapshot.value;
    if (!snap || !layer.extractable) return;
    const base = snap.filename.replace(/\.pdf$/i, "") || "document";
    const slice = snap.bytes.slice(0, layer.byteEnd);
    triggerPdfDownload(slice, `${base}-rev${layer.revision}-${layer.kind.toLowerCase()}.pdf`);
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
    ocgVisibility.value = next;
  }

  function soloOcgLayer(target: PdfOcgLayer): void {
    const layers = currentLayers.value?.ocgLayers ?? [];
    if (layers.length === 0) return;
    const next = new Map<string, boolean>();
    for (const layer of layers) {
      const visible = layer.id === target.id || (layer.locked && isOcgVisible(layer));
      next.set(layer.id, visible);
      next.set(`name:${layer.name}`, visible);
    }
    ocgVisibility.value = next;
  }

  function resetOcgLayers(): void {
    ocgVisibility.value = new Map();
  }

  return {
    currentLayers,
    layersLoading,
    layersError,
    activeRevision,
    activeRevisionLayer,
    previewBytes,
    previewSnapshotKey,
    ocgVisibility,
    loadLayers,
    retryLayers,
    cancelLayersRequest,
    resetLayersState,
    selectRevision,
    downloadRevision,
    isOcgVisible,
    toggleOcgLayer,
    soloOcgLayer,
    resetOcgLayers,
  };
}
