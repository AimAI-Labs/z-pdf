import { ref, shallowRef, watch, type Ref } from "vue";

export interface FilteredLinesResult {
  text: string;
  lineNumbers: number[];
}

export function useTextLineFilter(
  enabled: Ref<boolean>,
  text: Ref<string | undefined>,
  keyword: Ref<string>,
) {
  const filtered = shallowRef<FilteredLinesResult>();
  const filterError = ref(false);

  watch(
    () => [enabled.value, text.value, keyword.value.trim().toLowerCase()] as const,
    ([active, sourceText, query], _, onCleanup) => {
      filtered.value = undefined;
      filterError.value = false;
      if (!active || !sourceText || !query) return;

      let worker: Worker | undefined;
      const timer = window.setTimeout(() => {
        try {
          worker = new Worker(new URL("./textLineFilter.worker.ts", import.meta.url), {
            type: "module",
          });
        } catch {
          filterError.value = true;
          return;
        }
        worker.onmessage = (event: MessageEvent<FilteredLinesResult>) => {
          filtered.value = event.data;
          worker?.terminate();
        };
        worker.onerror = () => {
          filterError.value = true;
          worker?.terminate();
        };
        worker.postMessage({ text: sourceText, keyword: query });
      }, 150);

      onCleanup(() => {
        window.clearTimeout(timer);
        worker?.terminate();
      });
    },
  );

  return {
    filtered,
    filterError,
  };
}
