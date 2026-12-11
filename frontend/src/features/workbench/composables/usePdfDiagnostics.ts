import { ref, shallowRef, watch, type Ref } from "vue";
import {
  errorText,
  inspectPdfCosNode,
  inspectPdfCosRoot,
  inspectPdfPreflight,
  inspectPdfResources,
  type PdfCosNodeResult,
  type PdfCosRootResult,
  type PdfPreflightResult,
  type PdfResourcesResult,
} from "../api";
import { useSnapshotResource } from "./useSnapshotResource";
import type { PdfSnapshot } from "./useWorkbenchSnapshot";

export interface UsePdfDiagnosticsOptions {
  currentSnapshot: Ref<PdfSnapshot | undefined>;
  active: Ref<boolean>;
  subTab: Ref<string>;
  cosActive: Ref<boolean>;
}

export function parseCosObjRef(raw: string): { objNum: number; genNum: number } | undefined {
  const match = raw.trim().match(/^(\d+)(?:\s+(\d+)\s+R)?$/i);
  if (!match) return undefined;
  const objNum = Number.parseInt(match[1] ?? "", 10);
  const genNum = match[2] ? Number.parseInt(match[2], 10) : 0;
  if (!Number.isInteger(objNum) || objNum < 1) return undefined;
  return { objNum, genNum: Number.isInteger(genNum) && genNum >= 0 ? genNum : 0 };
}

export function usePdfDiagnostics(options: UsePdfDiagnosticsOptions) {
  const preflight = useSnapshotResource<PdfPreflightResult, PdfSnapshot>(
    options.currentSnapshot,
    (snapshot, signal) =>
      inspectPdfPreflight(snapshot.bytes, snapshot.filename, signal, snapshot.cacheKey),
  );

  const resources = useSnapshotResource<PdfResourcesResult, PdfSnapshot>(
    options.currentSnapshot,
    (snapshot, signal) =>
      inspectPdfResources(snapshot.bytes, snapshot.filename, signal, snapshot.cacheKey),
  );

  const cosRoot = useSnapshotResource<PdfCosRootResult, PdfSnapshot>(
    options.currentSnapshot,
    (snapshot, signal) =>
      inspectPdfCosRoot(snapshot.bytes, snapshot.filename, signal, snapshot.cacheKey),
  );

  const cosNodes = shallowRef(new Map<string, PdfCosNodeResult>());
  const cosLoadingRefs = shallowRef(new Set<string>());
  const cosErrors = shallowRef(new Map<string, string>());
  const activeCosTarget = ref<{ objNum: number; genNum: number; token: number } | null>(null);
  let cosAbort: AbortController | undefined;
  let cosTargetToken = 0;

  watch(() => options.currentSnapshot.value?.key, resetCosState);

  watch(
    [
      options.active,
      options.subTab,
      options.cosActive,
      () => options.currentSnapshot.value?.key,
      () => options.currentSnapshot.value?.inspected,
    ],
    ([active, subTab, cosActive]) => {
      const snapshot = options.currentSnapshot.value;
      if (!snapshot?.inspected) return;
      if (cosActive) {
        void cosRoot.load(snapshot);
      } else if (active && subTab === "preflight") {
        void preflight.load(snapshot);
      } else if (active && subTab === "resources") {
        void resources.load(snapshot);
      }
    },
  );

  async function loadCosNode(
    objNum: number,
    genNum = 0,
    includeStream = false,
  ): Promise<PdfCosNodeResult | undefined> {
    const snapshot = options.currentSnapshot.value;
    if (!snapshot?.inspected || objNum < 1) return undefined;
    const key = `${objNum} ${genNum} R`;
    const cached = cosNodes.value.get(key);
    if (cached && (!includeStream || cached.stream !== null)) {
      return cached;
    }

    const loadingNext = new Set(cosLoadingRefs.value);
    loadingNext.add(key);
    cosLoadingRefs.value = loadingNext;

    const errNext = new Map(cosErrors.value);
    errNext.delete(key);
    cosErrors.value = errNext;

    cosAbort ??= new AbortController();
    const signal = cosAbort.signal;
    const targetSnapKey = snapshot.key;

    try {
      const node = await inspectPdfCosNode(
        snapshot.bytes,
        snapshot.filename,
        objNum,
        genNum,
        includeStream,
        signal,
        snapshot.cacheKey,
      );
      if (signal.aborted || options.currentSnapshot.value?.key !== targetSnapKey) {
        return undefined;
      }
      const nextMap = new Map(cosNodes.value);
      nextMap.set(key, node);
      nextMap.set(node.objRef, node);
      cosNodes.value = nextMap;
      return node;
    } catch (failure) {
      if (signal.aborted || options.currentSnapshot.value?.key !== targetSnapKey) {
        return undefined;
      }
      const nextErr = new Map(cosErrors.value);
      nextErr.set(key, errorText(failure));
      cosErrors.value = nextErr;
      return undefined;
    } finally {
      if (!signal.aborted) {
        const nextLoading = new Set(cosLoadingRefs.value);
        nextLoading.delete(key);
        cosLoadingRefs.value = nextLoading;
      }
    }
  }

  function focusCosRef(rawRef: string): void {
    const parsed = parseCosObjRef(rawRef);
    if (!parsed) return;
    activeCosTarget.value = { ...parsed, token: ++cosTargetToken };
    void loadCosNode(parsed.objNum, parsed.genNum, false);
  }

  function resetCosState(): void {
    cosAbort?.abort();
    cosAbort = undefined;
    cosRoot.reset();
    cosNodes.value = new Map();
    cosLoadingRefs.value = new Set();
    cosErrors.value = new Map();
    activeCosTarget.value = null;
  }

  function resetDiagnosticsState(): void {
    preflight.reset();
    resources.reset();
    resetCosState();
  }

  return {
    preflight: preflight.data,
    preflightLoading: preflight.loading,
    preflightError: preflight.error,
    loadPreflight: () => {
      const snapshot = options.currentSnapshot.value;
      return snapshot?.inspected ? preflight.load(snapshot) : Promise.resolve();
    },
    retryPreflight: preflight.retry,
    resources: resources.data,
    resourcesLoading: resources.loading,
    resourcesError: resources.error,
    loadResources: () => {
      const snapshot = options.currentSnapshot.value;
      return snapshot?.inspected ? resources.load(snapshot) : Promise.resolve();
    },
    retryResources: resources.retry,
    cosRoot: cosRoot.data,
    cosRootLoading: cosRoot.loading,
    cosRootError: cosRoot.error,
    retryCosRoot: cosRoot.retry,
    cosNodes,
    cosLoadingRefs,
    cosErrors,
    activeCosTarget,
    loadCosNode,
    focusCosRef,
    resetDiagnosticsState,
  };
}
