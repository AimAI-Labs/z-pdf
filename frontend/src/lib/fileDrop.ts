import { onBeforeUnmount, onMounted, ref } from "vue";

export type ExtractedPdf = { file: File } | { error: string };

export function hasFileTransfer(dataTransfer: DataTransfer | null | undefined): boolean {
  if (!dataTransfer?.types) return false;
  return Array.from(dataTransfer.types).includes("Files");
}

export function isPdfFile(file: Pick<File, "name" | "type">): boolean {
  return file.type === "application/pdf" || /\.pdf$/i.test(file.name);
}

export function extractSinglePdfFile(
  dataTransfer: DataTransfer | null | undefined,
): ExtractedPdf | null {
  if (!dataTransfer) return null;

  const items = dataTransfer.items;
  if (items && items.length > 0) {
    const firstItem = items[0] as DataTransferItem & {
      webkitGetAsEntry?: () => { isDirectory?: boolean } | null;
    };
    if (firstItem?.webkitGetAsEntry?.()?.isDirectory) {
      return { error: "仅支持拖入 PDF 文件，不支持文件夹。" };
    }
  }

  const files = dataTransfer.files;
  if (!files || files.length === 0) {
    return hasFileTransfer(dataTransfer) ? { error: "未检测到可读取的 PDF 文件。" } : null;
  }
  if (files.length > 1) {
    return { error: "每次仅支持拖入 1 个 PDF 文件。" };
  }

  const file = files[0];
  if (!file) return null;
  if (!isPdfFile(file)) {
    return { error: "仅支持拖入 PDF 文件（.pdf）。" };
  }
  return { file };
}

export interface UseFileDropOptions {
  disabled: () => boolean;
  onFile: (file: File) => void;
  onError: (message: string) => void;
}

export function createFileDropHandlers(options: UseFileDropOptions) {
  const dragging = ref(false);
  let depth = 0;

  function reset() {
    depth = 0;
    dragging.value = false;
  }

  function onDragEnter(event: DragEvent) {
    if (!hasFileTransfer(event.dataTransfer)) return;
    event.preventDefault();
    depth += 1;
    if (!options.disabled()) {
      dragging.value = true;
    }
  }

  function onDragOver(event: DragEvent) {
    if (!hasFileTransfer(event.dataTransfer)) return;
    event.preventDefault();
    const isDisabled = options.disabled();
    if (event.dataTransfer) {
      event.dataTransfer.dropEffect = isDisabled ? "none" : "copy";
    }
    dragging.value = !isDisabled;
  }

  function onDragLeave(event: DragEvent) {
    if (!hasFileTransfer(event.dataTransfer)) return;
    depth = Math.max(0, depth - 1);
    if (depth === 0) {
      dragging.value = false;
    }
  }

  function onDrop(event: DragEvent) {
    if (!hasFileTransfer(event.dataTransfer)) return;
    event.preventDefault();
    reset();
    if (options.disabled()) return;

    const extracted = extractSinglePdfFile(event.dataTransfer);
    if (!extracted) return;
    if ("error" in extracted) {
      options.onError(extracted.error);
      return;
    }
    options.onFile(extracted.file);
  }

  return {
    dragging,
    reset,
    handlers: {
      dragenter: onDragEnter,
      dragover: onDragOver,
      dragleave: onDragLeave,
      drop: onDrop,
    },
  };
}

export function useFileDrop(options: UseFileDropOptions) {
  const controller = createFileDropHandlers(options);

  function onWindowDragOver(event: DragEvent) {
    if (!hasFileTransfer(event.dataTransfer) || event.defaultPrevented) return;
    event.preventDefault();
    if (event.dataTransfer) {
      event.dataTransfer.dropEffect = "none";
    }
  }

  function onWindowDrop(event: DragEvent) {
    if (!hasFileTransfer(event.dataTransfer)) return;
    if (!event.defaultPrevented) {
      event.preventDefault();
    }
    controller.reset();
  }

  onMounted(() => {
    window.addEventListener("dragover", onWindowDragOver);
    window.addEventListener("drop", onWindowDrop);
    window.addEventListener("dragend", controller.reset);
    window.addEventListener("blur", controller.reset);
  });

  onBeforeUnmount(() => {
    window.removeEventListener("dragover", onWindowDragOver);
    window.removeEventListener("drop", onWindowDrop);
    window.removeEventListener("dragend", controller.reset);
    window.removeEventListener("blur", controller.reset);
    controller.reset();
  });

  return controller;
}
