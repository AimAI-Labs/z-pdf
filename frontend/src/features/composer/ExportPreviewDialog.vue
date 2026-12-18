<script setup lang="ts">
import { ChevronLeft, ChevronRight, Download, LoaderCircle, Minus, Plus, X } from "@lucide/vue";
import {
  DialogContent,
  DialogOverlay,
  DialogPortal,
  DialogRoot,
  DialogTitle,
  DialogDescription,
  DialogClose,
} from "reka-ui";
import { ref } from "vue";
import { Button } from "@/components/ui/button";
import { triggerPdfDownload } from "@/lib/download";
import { formatBytes } from "@/lib/format";
import { MAX_ZOOM, MIN_ZOOM, stepZoom } from "../workbench/previewZoom";
import type { ComposedPdf } from "./composerApi";
import ExportPreviewPage from "./components/ExportPreviewPage.vue";

defineProps<{ pdf?: ComposedPdf }>();
const emit = defineEmits<{ close: [] }>();
const page = ref(1);
const zoom = ref(1);
</script>

<template>
  <DialogRoot :open="true" @update:open="!$event && emit('close')">
    <DialogPortal>
      <DialogOverlay class="fixed inset-0 z-[60] bg-black/45" />
      <DialogContent
        class="apple-overlay-shadow fixed inset-0 z-[60] m-auto flex h-dvh w-full flex-col overflow-hidden bg-card text-foreground outline-none sm:h-[92dvh] sm:w-[min(94vw,72rem)] sm:rounded-xl"
      >
        <header class="flex items-center gap-2.5 border-b border-foreground/[0.06] px-5 py-3">
          <div class="min-w-0 flex-1">
            <DialogTitle class="text-[15px] font-semibold tracking-[-0.015em] text-foreground">
              导出预览
            </DialogTitle>
            <DialogDescription class="mt-0.5 truncate text-[12px] text-muted-foreground">
              {{ pdf ? pdf.filename + " · " + formatBytes(pdf.bytes.byteLength) : "正在生成 PDF…" }}
            </DialogDescription>
          </div>
          <Button
            variant="default"
            size="sm"
            class="h-8 min-h-8 px-3 text-[12px]"
            :disabled="!pdf"
            @click="pdf && triggerPdfDownload(pdf.bytes, pdf.filename)"
          >
            <Download /> 下载 PDF
          </Button>
          <DialogClose as-child>
            <button
              type="button"
              class="flex size-7 shrink-0 items-center justify-center rounded-sm text-muted-foreground transition-[color,background-color,transform] duration-150 hover:bg-accent hover:text-foreground active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
              aria-label="关闭预览"
            >
              <X class="size-4" />
            </button>
          </DialogClose>
        </header>
        <p
          v-if="pdf?.fontWarning"
          role="status"
          class="border-b border-foreground/[0.06] bg-background px-5 py-1.5 text-[11px] text-muted-foreground"
        >
          {{ pdf.fontWarning }}
        </p>
        <ExportPreviewPage v-if="pdf" :pdf="pdf" :page="page" v-model:zoom="zoom" />
        <div v-else role="status" class="grid flex-1 place-items-center bg-muted">
          <LoaderCircle class="size-6 motion-safe:animate-spin" aria-label="正在生成 PDF" />
        </div>
        <footer
          v-if="pdf"
          class="flex flex-wrap items-center justify-center gap-1 border-t border-foreground/[0.06] bg-card px-3 py-1.5 text-[12px] tabular-nums"
        >
          <button
            type="button"
            aria-label="上一页"
            :disabled="page <= 1"
            class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
            @click="page--"
          >
            <ChevronLeft class="size-3.5" />
          </button>
          <span aria-live="polite" class="min-w-12 text-center text-muted-foreground">
            {{ page }} / {{ pdf.pageCount }}
          </span>
          <button
            type="button"
            aria-label="下一页"
            :disabled="page >= pdf.pageCount"
            class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
            @click="page++"
          >
            <ChevronRight class="size-3.5" />
          </button>
          <span aria-hidden="true" class="mx-1.5 h-4 w-px bg-foreground/[0.08]" />
          <button
            type="button"
            aria-label="缩小"
            :disabled="zoom <= MIN_ZOOM"
            class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
            @click="zoom = stepZoom(zoom, -1)"
          >
            <Minus class="size-3.5" />
          </button>
          <button
            type="button"
            class="inline-flex h-7 w-18 items-center justify-center rounded-[8px] px-2 text-[12px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring active:scale-[0.96] motion-reduce:active:scale-100"
            title="点击适合整页，按住 Ctrl 或 ⌘ 滚动预览区缩放"
            @click="zoom = 1"
          >
            {{ zoom === 1 ? "适合整页" : Math.round(zoom * 100) + "%" }}
          </button>
          <button
            type="button"
            aria-label="放大"
            :disabled="zoom >= MAX_ZOOM"
            class="inline-flex size-7 items-center justify-center rounded-[8px] text-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-40 active:scale-[0.95] motion-reduce:active:scale-100"
            @click="zoom = stepZoom(zoom, 1)"
          >
            <Plus class="size-3.5" />
          </button>
        </footer>
      </DialogContent>
    </DialogPortal>
  </DialogRoot>
</template>
