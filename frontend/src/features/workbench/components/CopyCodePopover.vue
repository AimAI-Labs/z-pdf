<script setup lang="ts">
import { Check, Code2, Copy, Eye, X } from "@lucide/vue";
import { ref } from "vue";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { useClipboardCopy } from "@/lib/clipboard";
import type { CodeSnippetItem } from "../fields/codeGenTools";

const props = withDefaults(
  defineProps<{
    label?: string;
    items: readonly CodeSnippetItem[];
    size?: "xs" | "sm";
    align?: "start" | "center" | "end";
    side?: "top" | "bottom" | "left" | "right";
  }>(),
  {
    label: "导出代码",
    size: "xs",
    align: "end",
    side: "bottom",
  },
);

const popoverOpen = ref(false);
const previewOpen = ref(false);
const previewItem = ref<CodeSnippetItem | null>(null);
const previewCode = ref("");

const { copiedKey, copy } = useClipboardCopy();

async function handleCopy(item: CodeSnippetItem) {
  await copy(item.generate(), item.id, `已复制 ${item.label} 到剪贴板。`);
}

function handlePreview(item: CodeSnippetItem) {
  previewItem.value = item;
  previewCode.value = item.generate();
  popoverOpen.value = false;
  previewOpen.value = true;
}
</script>

<template>
  <Popover v-model:open="popoverOpen">
    <PopoverTrigger as-child>
      <Button
        type="button"
        variant="outline"
        :size="props.size"
        :disabled="items.length === 0"
        title="生成并复制研发联调代码或数据契约"
      >
        <Code2 class="size-3" />
        {{ label }}
      </Button>
    </PopoverTrigger>
    <PopoverContent :side="side" :align="align" class="w-72 p-2">
      <div
        class="mb-1.5 px-2 text-[11px] font-semibold uppercase tracking-[0.04em] text-muted-foreground"
      >
        联调代码与契约
      </div>
      <div class="grid gap-1">
        <div
          v-for="item in items"
          :key="item.id"
          class="flex items-center justify-between gap-1.5 rounded-[9px] border border-transparent px-2 py-1.5 transition-colors hover:border-foreground/[0.08] hover:bg-foreground/[0.04]"
        >
          <button
            type="button"
            class="min-w-0 flex-1 text-left transition-transform active:scale-[0.98] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
            @click="handleCopy(item)"
          >
            <span
              class="block truncate text-[12px] font-semibold tracking-[-0.01em] text-foreground"
            >
              {{ item.label }}
            </span>
            <span class="block truncate text-[10px] text-muted-foreground">
              {{ item.hint }}
            </span>
          </button>
          <div class="flex shrink-0 items-center gap-0.5">
            <button
              type="button"
              class="inline-flex size-6 items-center justify-center rounded-[6px] text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted hover:text-foreground active:scale-[0.94] motion-reduce:active:scale-100"
              title="预览代码"
              @click="handlePreview(item)"
            >
              <Eye class="size-3.5" />
            </button>
            <button
              type="button"
              class="inline-flex size-6 items-center justify-center rounded-[6px] text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted hover:text-foreground active:scale-[0.94] motion-reduce:active:scale-100"
              title="复制到剪贴板"
              @click="handleCopy(item)"
            >
              <Check v-if="copiedKey === item.id" class="size-3.5 text-emerald-600" />
              <Copy v-else class="size-3.5" />
            </button>
          </div>
        </div>
      </div>
    </PopoverContent>
  </Popover>

  <Dialog v-model:open="previewOpen">
    <DialogContent
      class="flex max-h-[85dvh] max-w-[min(42rem,calc(100%-2rem))] flex-col overflow-hidden p-0"
    >
      <div
        class="flex shrink-0 items-start justify-between gap-3 border-b border-foreground/[0.06] px-6 py-4"
      >
        <div class="flex min-w-0 items-center gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-primary/10 text-primary"
          >
            <Code2 class="size-4.5" aria-hidden="true" />
          </div>
          <div class="min-w-0">
            <DialogTitle class="text-[16px] font-semibold tracking-[-0.015em] text-foreground">
              {{ previewItem?.label ?? "代码预览" }}
            </DialogTitle>
            <DialogDescription
              v-if="previewItem"
              class="mt-0.5 truncate text-[12px] text-muted-foreground"
            >
              {{ previewItem.hint }}
            </DialogDescription>
          </div>
        </div>
        <DialogClose as-child>
          <button
            type="button"
            class="flex size-7 shrink-0 items-center justify-center rounded-md text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-accent hover:text-foreground active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
            aria-label="关闭弹窗"
          >
            <X class="size-4" aria-hidden="true" />
          </button>
        </DialogClose>
      </div>

      <div class="min-h-0 flex-1 overflow-y-auto overscroll-contain px-6 py-4">
        <pre
          class="overflow-auto rounded-[11px] border border-foreground/[0.08] bg-background/80 p-4 font-mono text-[12px] leading-relaxed text-foreground select-all"
        ><code>{{ previewCode }}</code></pre>
      </div>

      <div
        class="flex shrink-0 items-center justify-end gap-2.5 border-t border-foreground/[0.06] bg-background/50 px-6 py-3.5"
      >
        <Button type="button" variant="outline" size="sm" @click="previewOpen = false">
          关闭
        </Button>
        <Button
          type="button"
          variant="default"
          size="sm"
          @click="copy(previewCode, previewItem?.id)"
        >
          <Check v-if="copiedKey === previewItem?.id" class="size-3.5" />
          <Copy v-else class="size-3.5" />
          复制全部
        </Button>
      </div>
    </DialogContent>
  </Dialog>
</template>
