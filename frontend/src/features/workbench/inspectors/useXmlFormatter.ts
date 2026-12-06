import { onBeforeUnmount, ref, watch, type Ref } from "vue";
import { toast } from "@/components/ui/toast";

export interface XmlFormatSource {
  xml: string;
  truncated: boolean;
}

export function useXmlFormatter(source: Ref<XmlFormatSource | undefined>) {
  const formattedXml = ref<string>();
  const showFormatted = ref(false);
  const formatting = ref(false);
  let workerInstance: Worker | undefined;

  function reset() {
    workerInstance?.terminate();
    workerInstance = undefined;
    formattedXml.value = undefined;
    showFormatted.value = false;
    formatting.value = false;
  }

  function toggle() {
    if (formattedXml.value !== undefined) {
      showFormatted.value = !showFormatted.value;
      return;
    }
    const current = source.value;
    if (!current?.xml || current.truncated || formatting.value) return;

    try {
      const worker = new Worker(new URL("./xmlFormat.worker.ts", import.meta.url), {
        type: "module",
      });
      workerInstance = worker;
      formatting.value = true;
      const finish = (text: string | null) => {
        worker.terminate();
        if (workerInstance !== worker) return;
        workerInstance = undefined;
        formatting.value = false;
        if (text === null) {
          toast.error("此分包无法格式化，仍可查看原始 XML。");
          return;
        }
        formattedXml.value = text;
        showFormatted.value = true;
      };
      worker.onmessage = (event: MessageEvent<{ text: string | null }>) => finish(event.data.text);
      worker.onerror = () => finish(null);
      worker.postMessage(current.xml);
    } catch {
      workerInstance?.terminate();
      workerInstance = undefined;
      formatting.value = false;
      toast.error("无法启动 XML 格式化。");
    }
  }

  watch(source, reset);
  onBeforeUnmount(() => {
    workerInstance?.terminate();
    workerInstance = undefined;
  });

  return {
    formattedXml,
    showFormatted,
    formatting,
    toggle,
  };
}
