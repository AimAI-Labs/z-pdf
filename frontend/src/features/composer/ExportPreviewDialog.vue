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
        <header class="flex items-center gap-3 border-b px-4 py-3">
          <div class="min-w-0 flex-1">
            <DialogTitle class="text-base font-semibold">导出预览</DialogTitle>
            <DialogDescription class="truncate text-xs text-muted-foreground">
              {{ pdf ? pdf.filename + " · " + formatBytes(pdf.bytes.byteLength) : "正在生成 PDF…" }}
            </DialogDescription>
          </div>
          <Button
            variant="default"
            size="sm"
            :disabled="!pdf"
            @click="pdf && triggerPdfDownload(pdf.bytes, pdf.filename)"
          >
            <Download /> 下载 PDF
          </Button>
          <DialogClose as-child>
            <Button variant="ghost" size="icon" aria-label="关闭预览"><X /></Button>
          </DialogClose>
        </header>
        <p
          v-if="pdf?.fontWarning"
          role="status"
          class="border-b bg-muted px-4 py-2 text-xs text-foreground"
        >
          {{ pdf.fontWarning }}
        </p>
        <ExportPreviewPage v-if="pdf" :pdf="pdf" :page="page" v-model:zoom="zoom" />
        <div v-else role="status" class="grid flex-1 place-items-center bg-muted">
          <LoaderCircle class="size-6 motion-safe:animate-spin" aria-label="正在生成 PDF" />
        </div>
        <footer
          v-if="pdf"
          class="flex flex-wrap items-center justify-center gap-1 border-t p-2 text-[13px] tabular-nums sm:gap-2"
        >
          <Button
            variant="ghost"
            size="icon"
            aria-label="上一页"
            :disabled="page <= 1"
            @click="page--"
            ><ChevronLeft
          /></Button>
          <span aria-live="polite" class="min-w-16 text-center"
            >{{ page }} / {{ pdf.pageCount }}</span
          >
          <Button
            variant="ghost"
            size="icon"
            aria-label="下一页"
            :disabled="page >= pdf.pageCount"
            @click="page++"
            ><ChevronRight
          /></Button>
          <span class="mx-2 h-5 w-px bg-border" />
          <Button
            variant="ghost"
            size="icon"
            aria-label="缩小"
            :disabled="zoom <= MIN_ZOOM"
            @click="zoom = stepZoom(zoom, -1)"
            ><Minus
          /></Button>
          <Button
            variant="ghost"
            size="sm"
            class="w-20"
            title="点击适合整页，按住 Ctrl 或 ⌘ 滚动预览区缩放"
            @click="zoom = 1"
            >{{ zoom === 1 ? "适合整页" : Math.round(zoom * 100) + "%" }}</Button
          >
          <Button
            variant="ghost"
            size="icon"
            aria-label="放大"
            :disabled="zoom >= MAX_ZOOM"
            @click="zoom = stepZoom(zoom, 1)"
            ><Plus
          /></Button>
        </footer>
      </DialogContent>
    </DialogPortal>
  </DialogRoot>
</template>
