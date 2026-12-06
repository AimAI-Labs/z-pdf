import { computed, onBeforeUnmount, ref, shallowRef, type Ref } from "vue";
import { errorText } from "../api";

export interface SnapshotResourceTarget {
  key: string;
  filename: string;
  bytes: Uint8Array;
  cacheKey?: string;
  inspected?: unknown;
}

export function useSnapshotResource<TData, TSnapshot extends SnapshotResourceTarget>(
  currentSnapshot: Ref<TSnapshot | undefined>,
  fetcher: (snapshot: TSnapshot, signal: AbortSignal) => Promise<TData>,
  onLoaded?: (data: TData, meta: { force: boolean }) => void,
) {
  const cache = shallowRef<{ snapshotKey: string; data: TData }>();
  const loading = ref(false);
  const error = ref("");

  let activeRequest: AbortController | undefined;
  let activeRequestKey: string | undefined;

  const currentData = computed(() => {
    const key = currentSnapshot.value?.key;
    const entry = cache.value;
    return key && entry?.snapshotKey === key ? entry.data : undefined;
  });

  function cancel(): void {
    activeRequest?.abort();
    activeRequest = undefined;
    activeRequestKey = undefined;
    loading.value = false;
  }

  function reset(): void {
    error.value = "";
    cancel();
    if (cache.value?.snapshotKey !== currentSnapshot.value?.key) {
      cache.value = undefined;
    }
  }

  async function load(snapshot: TSnapshot, force = false): Promise<void> {
    if (!snapshot.inspected) return;
    if (!force && cache.value?.snapshotKey === snapshot.key) return;
    if (!force && loading.value && activeRequestKey === snapshot.key) return;

    cancel();
    const request = new AbortController();
    activeRequest = request;
    activeRequestKey = snapshot.key;
    loading.value = true;
    error.value = "";

    try {
      const data = await fetcher(snapshot, request.signal);
      if (request.signal.aborted || currentSnapshot.value?.key !== snapshot.key) return;
      cache.value = { snapshotKey: snapshot.key, data };
      onLoaded?.(data, { force });
    } catch (failure) {
      if (request.signal.aborted || currentSnapshot.value?.key !== snapshot.key) return;
      error.value = errorText(failure);
    } finally {
      if (activeRequest === request) {
        activeRequest = undefined;
        activeRequestKey = undefined;
        loading.value = false;
      }
    }
  }

  function retry(): void {
    const snapshot = currentSnapshot.value;
    if (snapshot?.inspected) {
      void load(snapshot, true);
    }
  }

  onBeforeUnmount(cancel);

  return {
    data: currentData,
    loading,
    error,
    load,
    retry,
    cancel,
    reset,
  };
}
