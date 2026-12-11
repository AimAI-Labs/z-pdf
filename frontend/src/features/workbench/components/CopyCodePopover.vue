<script setup lang="ts">
import { Check, Code2, Copy, Eye } from "@lucide/vue";
import { ref } from "vue";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogTitle } from "@/components/ui/dialog";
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
      <div class="mb-1.5 px-1.5 text-[11px] font-semibold text-foreground">研发联调代码与契约</div>
      <div class="grid gap-1">
        <div
          v-for="item in items"
          :key="item.id"
          class="flex items-center justify-between gap-1.5 rounded-md border border-transparent px-2 py-1.5 transition-colors hover:border-foreground/[0.08] hover:bg-foreground/[0.03]"
        >
          <button type="button" class="min-w-0 flex-1 text-left" @click="handleCopy(item)">
            <span class="block truncate text-[12px] font-medium text-foreground">
              {{ item.label }}
            </span>
            <span class="block truncate text-[10px] text-muted-foreground">
              {{ item.hint }}
            </span>
          </button>
          <div class="flex shrink-0 items-center gap-0.5">
            <button
              type="button"
              class="inline-flex size-6 items-center justify-center rounded text-muted-foreground hover:bg-muted hover:text-foreground"
              title="预览代码"
              @click="handlePreview(item)"
            >
              <Eye class="size-3.5" />
            </button>
            <button
              type="button"
              class="inline-flex size-6 items-center justify-center rounded text-muted-foreground hover:bg-muted hover:text-foreground"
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
    <DialogContent class="max-w-2xl">
      <div class="flex items-start justify-between gap-2">
        <div class="space-y-0.5">
          <DialogTitle class="text-[15px] font-semibold">
            {{ previewItem?.label ?? "代码预览" }}
          </DialogTitle>
          <DialogDescription v-if="previewItem" class="text-[12px] text-muted-foreground">
            {{ previewItem.hint }}
          </DialogDescription>
        </div>
        <Button
          type="button"
          variant="outline"
          size="xs"
          @click="copy(previewCode, previewItem?.id)"
        >
          <Check v-if="copiedKey === previewItem?.id" class="size-3 text-emerald-600" />
          <Copy v-else class="size-3" />
          复制全部
        </Button>
      </div>
      <pre
        class="max-h-[55vh] overflow-auto rounded-md border border-foreground/[0.08] bg-muted/40 p-3 font-mono text-[12px] leading-relaxed text-foreground select-all"
      ><code>{{ previewCode }}</code></pre>
    </DialogContent>
  </Dialog>
</template>
