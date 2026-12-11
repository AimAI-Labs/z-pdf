import { watch, type Ref } from "vue";
import { inspectPdfResources, type PdfResourcesResult } from "../api";
import { useSnapshotResource } from "./useSnapshotResource";
import type { PdfSnapshot } from "./useWorkbenchSnapshot";

export interface UsePdfDiagnosticsOptions {
  currentSnapshot: Ref<PdfSnapshot | undefined>;
  active: Ref<boolean>;
  subTab: Ref<string>;
}

export function usePdfDiagnostics(options: UsePdfDiagnosticsOptions) {
  const resources = useSnapshotResource<PdfResourcesResult, PdfSnapshot>(
    options.currentSnapshot,
    (snapshot, signal) =>
      inspectPdfResources(snapshot.bytes, snapshot.filename, signal, snapshot.cacheKey),
  );

  watch(
    [options.active, options.subTab, () => options.currentSnapshot.value?.key],
    ([active, subTab]) => {
      const snapshot = options.currentSnapshot.value;
      if (!active || !snapshot?.inspected) return;
      if (subTab === "resources") {
        void resources.load(snapshot);
      }
    },
  );

  function resetDiagnosticsState(): void {
    resources.reset();
  }

  return {
    resources: resources.data,
    resourcesLoading: resources.loading,
    resourcesError: resources.error,
    loadResources: () => {
      const snapshot = options.currentSnapshot.value;
      if (snapshot?.inspected) return resources.load(snapshot);
      return Promise.resolve();
    },
    retryResources: resources.retry,
    resetDiagnosticsState,
  };
}
