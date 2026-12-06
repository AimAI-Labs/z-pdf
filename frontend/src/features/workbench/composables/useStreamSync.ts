import { computed, ref, shallowRef, type Ref } from "vue";
import { toast } from "@/components/ui/toast";
import { inspectPdfStream, type PdfStreamResult, type StreamHighlight } from "../api";
import { streamEventKey } from "../streamSearch";
import { useSnapshotResource } from "./useSnapshotResource";
import type { PdfSnapshot } from "./useWorkbenchSnapshot";

export interface UseStreamSyncOptions {
  currentSnapshot: Ref<PdfSnapshot | undefined>;
  base64Open: Ref<boolean>;
  tab: Ref<string>;
  dynamicXfa: Ref<boolean>;
  page: Ref<number>;
}

export function useStreamSync(options: UseStreamSyncOptions) {
  const streamKeyword = ref("");
  const activeStreamItem = shallowRef<StreamHighlight & { key: string }>();
  const hoveredStreamItem = shallowRef<StreamHighlight & { key: string }>();
  const streamRevealToken = ref(0);
  const streamScrollToken = ref(0);
  const streamFlashToken = ref(0);

  const {
    data: currentStream,
    loading: streamLoading,
    error: streamError,
    load: loadStream,
    retry: retryStream,
    cancel: cancelStreamRequest,
    reset: resetStreamResource,
  } = useSnapshotResource<PdfStreamResult, PdfSnapshot>(
    options.currentSnapshot,
    (snapshot, signal) =>
      inspectPdfStream(snapshot.bytes, snapshot.filename, signal, snapshot.cacheKey),
    (data) => {
      if (data.cacheHit) {
        toast.info("已读取服务端缓存解析页面数据流，未重复上传 PDF。");
      }
    },
  );

  const streamSyncEnabled = computed(
    () => !options.base64Open.value && options.tab.value === "stream" && !options.dynamicXfa.value,
  );

  function resetStreamState(): void {
    activeStreamItem.value = undefined;
    hoveredStreamItem.value = undefined;
    const prevSameKey = Boolean(currentStream.value);
    resetStreamResource();
    if (!prevSameKey) {
      streamKeyword.value = "";
    }
  }

  function handleSelectStreamEvent(payload: StreamHighlight & { eventIndex: number }): void {
    activeStreamItem.value = {
      key: streamEventKey(payload.pageNumber, payload.eventIndex),
      pageNumber: payload.pageNumber,
      rect: payload.rect,
      kind: payload.kind,
    };
    options.page.value = payload.pageNumber;
    streamScrollToken.value += 1;
    streamFlashToken.value += 1;
  }

  function handlePreviewSelectStreamEvent(payload: StreamHighlight & { eventIndex: number }): void {
    activeStreamItem.value = {
      key: streamEventKey(payload.pageNumber, payload.eventIndex),
      pageNumber: payload.pageNumber,
      rect: payload.rect,
      kind: payload.kind,
    };
    options.page.value = payload.pageNumber;
    streamRevealToken.value += 1;
  }

  function handleHoverStreamEvent(
    payload: (StreamHighlight & { eventIndex: number }) | undefined,
  ): void {
    hoveredStreamItem.value = payload
      ? {
          key: streamEventKey(payload.pageNumber, payload.eventIndex),
          pageNumber: payload.pageNumber,
          rect: payload.rect,
          kind: payload.kind,
        }
      : undefined;
  }

  function bumpScrollToken(): void {
    streamScrollToken.value += 1;
  }

  return {
    streamKeyword,
    activeStreamItem,
    hoveredStreamItem,
    streamRevealToken,
    streamScrollToken,
    streamFlashToken,
    currentStream,
    streamLoading,
    streamError,
    streamSyncEnabled,
    loadStream,
    retryStream,
    cancelStreamRequest,
    resetStreamState,
    handleSelectStreamEvent,
    handlePreviewSelectStreamEvent,
    handleHoverStreamEvent,
    bumpScrollToken,
  };
}
