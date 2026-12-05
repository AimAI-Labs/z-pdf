import { describe, expect, it, vi } from "vite-plus/test";
import {
  createFileDropHandlers,
  extractSinglePdfFile,
  hasFileTransfer,
  isPdfFile,
} from "./fileDrop";

function createDataTransfer(options: {
  types?: string[];
  files?: File[];
  directory?: boolean;
}): DataTransfer {
  const files = options.files ?? [];
  const fileList = Object.assign([...files], {
    item: (index: number) => files[index] ?? null,
  }) as unknown as FileList;

  const items = options.directory
    ? ([
        {
          webkitGetAsEntry: () => ({ isDirectory: true }),
        },
      ] as unknown as DataTransferItemList)
    : ([] as unknown as DataTransferItemList);

  return {
    dropEffect: "none",
    types: options.types ?? (files.length > 0 ? ["Files"] : []),
    files: fileList,
    items,
  } as unknown as DataTransfer;
}

function createDragEvent(dataTransfer: DataTransfer | null) {
  let defaultPrevented = false;
  return {
    dataTransfer,
    get defaultPrevented() {
      return defaultPrevented;
    },
    preventDefault: () => {
      defaultPrevented = true;
    },
  } as unknown as DragEvent;
}

describe("fileDrop", () => {
  it("detects file transfers while ignoring plain text drags", () => {
    expect(hasFileTransfer(createDataTransfer({ types: ["Files"] }))).toBe(true);
    expect(hasFileTransfer(createDataTransfer({ types: ["text/plain", "text/html"] }))).toBe(false);
    expect(hasFileTransfer(null)).toBe(false);
  });

  it("recognizes pdf files by MIME type or case-insensitive extension", () => {
    expect(isPdfFile(new File(["%PDF-1.7"], "doc.pdf", { type: "application/pdf" }))).toBe(true);
    expect(isPdfFile(new File(["%PDF-1.7"], "DOC.PDF", { type: "" }))).toBe(true);
    expect(isPdfFile(new File(["%PDF-1.7"], "unnamed", { type: "application/pdf" }))).toBe(true);
    expect(isPdfFile(new File(["hello"], "note.txt", { type: "text/plain" }))).toBe(false);
  });

  it("accepts a single pdf file", () => {
    const file = new File(["%PDF-1.7"], "sample.pdf", { type: "application/pdf" });
    const result = extractSinglePdfFile(createDataTransfer({ files: [file] }));
    expect(result).toEqual({ file });
  });

  it("rejects multiple files, non-pdf files, and directories", () => {
    const pdfA = new File(["%PDF-1.7"], "a.pdf", { type: "application/pdf" });
    const pdfB = new File(["%PDF-1.7"], "b.pdf", { type: "application/pdf" });
    const image = new File(["png"], "seal.png", { type: "image/png" });

    expect(extractSinglePdfFile(createDataTransfer({ files: [pdfA, pdfB] }))).toEqual({
      error: "每次仅支持拖入 1 个 PDF 文件。",
    });
    expect(extractSinglePdfFile(createDataTransfer({ files: [image] }))).toEqual({
      error: "仅支持拖入 PDF 文件（.pdf）。",
    });
    expect(extractSinglePdfFile(createDataTransfer({ types: ["Files"], directory: true }))).toEqual(
      {
        error: "仅支持拖入 PDF 文件，不支持文件夹。",
      },
    );
  });

  it("tracks nested dragenter/dragleave without flickering and delivers dropped pdf", () => {
    const onFile = vi.fn();
    const onError = vi.fn();
    const { dragging, handlers } = createFileDropHandlers({
      disabled: () => false,
      onFile,
      onError,
    });

    const file = new File(["%PDF-1.7"], "contract.pdf", { type: "application/pdf" });
    const dt = createDataTransfer({ files: [file] });

    handlers.dragenter(createDragEvent(dt));
    handlers.dragenter(createDragEvent(dt));
    expect(dragging.value).toBe(true);

    handlers.dragleave(createDragEvent(dt));
    expect(dragging.value).toBe(true);

    handlers.dragover(createDragEvent(dt));
    expect(dt.dropEffect).toBe("copy");

    const dropEvent = createDragEvent(dt);
    handlers.drop(dropEvent);
    expect(dropEvent.defaultPrevented).toBe(true);
    expect(dragging.value).toBe(false);
    expect(onFile).toHaveBeenCalledWith(file);
    expect(onError).not.toHaveBeenCalled();
  });

  it("prevents browser navigation and ignores drop while disabled", () => {
    const onFile = vi.fn();
    const onError = vi.fn();
    const { dragging, handlers } = createFileDropHandlers({
      disabled: () => true,
      onFile,
      onError,
    });

    const file = new File(["%PDF-1.7"], "busy.pdf", { type: "application/pdf" });
    const dt = createDataTransfer({ files: [file] });
    const overEvent = createDragEvent(dt);
    handlers.dragover(overEvent);
    expect(overEvent.defaultPrevented).toBe(true);
    expect(dt.dropEffect).toBe("none");
    expect(dragging.value).toBe(false);

    const dropEvent = createDragEvent(dt);
    handlers.drop(dropEvent);
    expect(dropEvent.defaultPrevented).toBe(true);
    expect(onFile).not.toHaveBeenCalled();
    expect(onError).not.toHaveBeenCalled();
  });
});
