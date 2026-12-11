import { nextTick, onBeforeUnmount, ref, shallowRef, watch, type Ref } from "vue";
import {
  enqueuePdfDestroy,
  loadDocument,
  loadPdfModule,
  type LoadingTask,
  type PdfDocument,
} from "@/lib/pdfjs";
import type { XfaEntry } from "../api";
import { findXfaPageField, findXfaTemplatePageField } from "../xfaLocate";

export interface PdfLocalMetadataInfo {
  title?: string | null;
  author?: string | null;
  subject?: string | null;
  keywords?: string | null;
  creator?: string | null;
  producer?: string | null;
  creationDate?: string | null;
  modDate?: string | null;
  trapped?: string | null;
  linearized?: boolean;
  hasSignature?: boolean;
  tagged?: boolean;
  language?: string | null;
}

function cleanLocalMetaString(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}

function cleanTrappedValue(value: unknown): string | null {
  if (typeof value === "string") return cleanLocalMetaString(value);
  if (value && typeof value === "object" && "name" in value) {
    return cleanLocalMetaString((value as { name?: unknown }).name);
  }
  return null;
}

export interface UsePdfDocumentOptions {
  bytes: Ref<Uint8Array>;
  snapshotKey: Ref<string>;
  onLoaded: (
    snapshotKey: string,
    pageCount: number,
    dynamicXfa: boolean,
    sameSource: boolean,
  ) => void;
  onBeforeReset?: () => void;
}

function stripRevisionSuffix(key: string | undefined): string {
  return key ? key.replace(/:rev:\d+$/, "") : "";
}

function isSameSourceSnapshot(prevKey: string | undefined, nextKey: string): boolean {
  const prevBase = stripRevisionSuffix(prevKey);
  const nextBase = stripRevisionSuffix(nextKey);
  return Boolean(prevBase && nextBase && prevBase === nextBase);
}

export function usePdfDocument(options: UsePdfDocumentOptions) {
  const pdfDocument = shallowRef<PdfDocument>();
  const loadError = ref("");
  const xfaFallback = ref(false);
  const hasAcroForm = ref(false);
  const hasXfa = ref(false);
  const pdfVersion = ref("");
  const pdfMetadataInfo = shallowRef<PdfLocalMetadataInfo | null>(null);
  let activeTask: LoadingTask | undefined;
  let pendingTask: LoadingTask | undefined;

  onBeforeUnmount(() => {
    const pending = pendingTask;
    const active = activeTask;
    pendingTask = undefined;
    activeTask = undefined;
    if (pending) void enqueuePdfDestroy(pending);
    if (active && active !== pending) void enqueuePdfDestroy(active);
  });

  watch(
    () => options.snapshotKey.value,
    (snapshotKey, prevKey, onCleanup) => {
      const sameSource = Boolean(pdfDocument.value) && isSameSourceSnapshot(prevKey, snapshotKey);

      if (!sameSource) {
        pdfDocument.value = undefined;
        loadError.value = "";
        xfaFallback.value = false;
        hasAcroForm.value = false;
        hasXfa.value = false;
        pdfVersion.value = "";
        pdfMetadataInfo.value = null;
        options.onBeforeReset?.();
        if (activeTask) {
          const previousActive = activeTask;
          activeTask = undefined;
          void enqueuePdfDestroy(previousActive);
        }
      }

      const bytes = options.bytes.value;
      let cancelled = false;
      let task: LoadingTask | undefined;

      onCleanup(() => {
        cancelled = true;
        if (pendingTask) {
          const taskToDestroy = pendingTask;
          pendingTask = undefined;
          void enqueuePdfDestroy(taskToDestroy);
        }
      });

      void (async () => {
        try {
          await enqueuePdfDestroy(undefined);
          const pdf = await loadPdfModule();
          if (cancelled) return;
          task = loadDocument(pdf, bytes);
          pendingTask = task;
          let fallback = false;
          let xfaError: unknown;
          let loaded = await task.promise.catch((error: unknown) => {
            if (!(error instanceof Error) || error.name !== "UnknownErrorException") throw error;
            xfaError = error;
            return undefined;
          });
          if (cancelled) return;
          if (!loaded || (loaded.isPureXfa && loaded.numPages === 0)) {
            // PDF.js can reject an unsupported XFA layout before returning the built-in pages.
            fallback = true;
            if (import.meta.env.DEV) {
              console.warn(
                "[PdfPreview] XFA layout fallback to built-in pages",
                xfaError ?? "PDF.js produced 0 XFA pages",
              );
            }
            const failedTask = task;
            task = undefined;
            if (pendingTask === failedTask) pendingTask = undefined;
            await enqueuePdfDestroy(failedTask);
            if (cancelled) return;
            task = loadDocument(pdf, bytes, false);
            pendingTask = task;
            loaded = await task.promise;
          }
          if (!cancelled) {
            const previousActive = activeTask;
            activeTask = task;
            if (pendingTask === task) pendingTask = undefined;
            loadError.value = "";
            xfaFallback.value = fallback;
            pdfDocument.value = loaded;
            if (previousActive && previousActive !== task) {
              void nextTick(() => {
                void enqueuePdfDestroy(previousActive);
              });
            }
            void loaded
              .getMetadata()
              .then((meta) => {
                if (cancelled) return;
                hasAcroForm.value = Boolean(meta?.info?.IsAcroFormPresent);
                hasXfa.value = Boolean(meta?.info?.IsXFAPresent);
                pdfVersion.value =
                  typeof meta?.info?.PDFFormatVersion === "string"
                    ? meta.info.PDFFormatVersion.trim()
                    : "";
                pdfMetadataInfo.value = meta?.info
                  ? {
                      title: cleanLocalMetaString(meta.info.Title),
                      author: cleanLocalMetaString(meta.info.Author),
                      subject: cleanLocalMetaString(meta.info.Subject),
                      keywords: cleanLocalMetaString(meta.info.Keywords),
                      creator: cleanLocalMetaString(meta.info.Creator),
                      producer: cleanLocalMetaString(meta.info.Producer),
                      creationDate: cleanLocalMetaString(meta.info.CreationDate),
                      modDate: cleanLocalMetaString(meta.info.ModDate),
                      trapped: cleanTrappedValue(meta.info.Trapped),
                      linearized:
                        typeof meta.info.IsLinearized === "boolean"
                          ? meta.info.IsLinearized
                          : undefined,
                      hasSignature:
                        typeof meta.info.IsSignaturesPresent === "boolean"
                          ? meta.info.IsSignaturesPresent
                          : undefined,
                      tagged:
                        typeof meta.info.IsTagged === "boolean" ? meta.info.IsTagged : undefined,
                      language: cleanLocalMetaString(meta.info.Language),
                    }
                  : null;
                if (
                  import.meta.env.DEV &&
                  !loaded.isPureXfa &&
                  !fallback &&
                  meta?.info?.IsXFAPresent
                ) {
                  console.info("[PdfPreview] XFA document rendered as built-in pages", {
                    isAcroFormPresent: Boolean(meta.info.IsAcroFormPresent),
                    isPureXfa: loaded.isPureXfa,
                  });
                }
              })
              .catch(() => undefined);
            options.onLoaded(
              snapshotKey,
              loaded.numPages,
              Boolean(loaded.isPureXfa && !fallback),
              sameSource,
            );
          }
        } catch (error) {
          if (task && pendingTask === task) {
            pendingTask = undefined;
            void enqueuePdfDestroy(task);
          }
          if (!cancelled) {
            if (activeTask) {
              const previousActive = activeTask;
              activeTask = undefined;
              void enqueuePdfDestroy(previousActive);
            }
            pdfDocument.value = undefined;
            if (import.meta.env.DEV) console.error("[PdfPreview] load failed", error);
            loadError.value = "PDF 加载失败。请检查文件完整性或同源预览资源。";
          }
        }
      })();
    },
    { immediate: true },
  );

  async function locateXfaField(entry: XfaEntry, snapshotKey: string, isCurrent: () => boolean) {
    const document = pdfDocument.value;
    if (!document?.isPureXfa || snapshotKey !== options.snapshotKey.value) return;
    return findXfaPageField(
      document,
      entry,
      () =>
        options.snapshotKey.value === snapshotKey && pdfDocument.value === document && isCurrent(),
    );
  }

  async function locateXfaTemplateField(
    target: { somPath: string; name: string },
    snapshotKey: string,
    isCurrent: () => boolean,
  ) {
    const document = pdfDocument.value;
    if (!document?.isPureXfa || snapshotKey !== options.snapshotKey.value) return;
    return findXfaTemplatePageField(
      document,
      target,
      () =>
        options.snapshotKey.value === snapshotKey && pdfDocument.value === document && isCurrent(),
    );
  }

  return {
    pdfDocument,
    loadError,
    xfaFallback,
    hasAcroForm,
    hasXfa,
    pdfVersion,
    pdfMetadataInfo,
    locateXfaField,
    locateXfaTemplateField,
  };
}
