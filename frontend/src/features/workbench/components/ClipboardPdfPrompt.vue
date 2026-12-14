<script setup lang="ts">
import { ClipboardPaste, FileSearch } from "@lucide/vue";
import { computed } from "vue";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import { formatBytes } from "@/lib/format";

const props = defineProps<{
  open: boolean;
  size: number;
}>();

const emit = defineEmits<{
  "update:open": [open: boolean];
  accept: [];
}>();

const sizeLabel = computed(() => formatBytes(props.size));
</script>

<template>
  <Dialog :open="open" @update:open="(next) => emit('update:open', next)">
    <DialogContent class="gap-5 p-4 sm:p-6">
      <div class="flex items-start gap-3">
        <span
          class="mt-0.5 flex size-9 shrink-0 items-center justify-center rounded-full bg-primary/10 text-primary"
          aria-hidden="true"
        >
          <ClipboardPaste class="size-4.5" />
        </span>
        <div class="space-y-1.5">
          <DialogTitle class="text-[17px] font-semibold tracking-[-0.018em] text-foreground">
            检测到剪贴板中的 PDF Base64
          </DialogTitle>
          <DialogDescription
            class="text-[14px] leading-relaxed tracking-[-0.01em] text-muted-foreground"
          >
            剪贴板内容是一份约 {{ sizeLabel }} 的
            PDF。解析后将解码载入工作台，并上传至本地服务解析字段与签章。
          </DialogDescription>
        </div>
      </div>
      <div class="flex flex-wrap justify-end gap-2.5">
        <DialogClose as-child>
          <Button type="button" variant="outline" size="sm"> 忽略 </Button>
        </DialogClose>
        <Button type="button" size="sm" @click="emit('accept')">
          <FileSearch class="size-3.5" />
          解析并载入
        </Button>
      </div>
    </DialogContent>
  </Dialog>
</template>
