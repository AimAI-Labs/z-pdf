<script setup lang="ts">
import { ArrowDown, ArrowUp, Crop, Layers, LoaderCircle, Plus, Trash2, X } from "@lucide/vue";
import { computed, ref, useTemplateRef, watch } from "vue";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import { toast } from "@/components/ui/toast";
import { formatBytes } from "@/lib/format";
import type { PageCropMargin } from "../types";

const MAX_TOTAL_MERGE_BYTES = 25 * 1024 * 1024;
const MAX_MERGE_FILES = 10;

interface MergeQueueItem {
  id: number;
  filename: string;
  bytes: Uint8Array;
  fromCurrent?: boolean;
}

const props = defineProps<{
  cropOpen: boolean;
  mergeOpen: boolean;
  snapshotKey?: string;
  selectedPages: readonly number[];
  pageCount: number;
  currentFilename?: string;
  currentBytes?: Uint8Array;
  busy: boolean;
}>();

const emit = defineEmits<{
  "update:crop-open": [open: boolean];
  "update:merge-open": [open: boolean];
  "submit-crop": [crop: PageCropMargin];
  "submit-merge": [files: Array<{ filename: string; bytes: Uint8Array }>];
}>();

const top = ref(0);
const right = ref(0);
const bottom = ref(0);
const left = ref(0);
const cropScope = ref<"selected" | "all">("selected");

const mergeInput = useTemplateRef<HTMLInputElement>("mergeInput");
const mergeQueue = ref<MergeQueueItem[]>([]);
let nextItemId = 1;
let mergeSession = 0;
const reading = ref(false);

watch(
  () => props.cropOpen,
  (open) => {
    if (!open) return;
    top.value = 0;
    right.value = 0;
    bottom.value = 0;
    left.value = 0;
    cropScope.value = props.selectedPages.length > 0 ? "selected" : "all";
  },
  { immediate: true },
);

const hasCropMargin = computed(
  () => top.value > 0 || right.value > 0 || bottom.value > 0 || left.value > 0,
);

const totalMergeBytes = computed(() =>
  mergeQueue.value.reduce((acc, item) => acc + item.bytes.byteLength, 0),
);

const mergeOverLimit = computed(() => totalMergeBytes.value > MAX_TOTAL_MERGE_BYTES);

watch(
  [() => props.mergeOpen, () => props.snapshotKey],
  ([open, key]) => {
    mergeSession++;
    reading.value = false;
    mergeQueue.value = [];
    if (open && key && props.currentBytes && props.currentFilename) appendCurrentDocument();
  },
  { immediate: true },
);

function submitCrop() {
  if (!hasCropMargin.value) {
    toast.error("请至少输入一个大于 0 的裁剪边距（pt）。");
    return;
  }
  emit("submit-crop", {
    top: Math.max(0, Number(top.value) || 0),
    right: Math.max(0, Number(right.value) || 0),
    bottom: Math.max(0, Number(bottom.value) || 0),
    left: Math.max(0, Number(left.value) || 0),
    targetPages:
      cropScope.value === "selected" && props.selectedPages.length > 0
        ? [...props.selectedPages]
        : undefined,
  });
}

function appendCurrentDocument() {
  if (!props.currentBytes || !props.currentFilename || reading.value || props.busy) return;
  if (totalMergeBytes.value + props.currentBytes.byteLength > MAX_TOTAL_MERGE_BYTES) {
    toast.error("加入当前文档后将超过合并上限 25 MiB。");
    return;
  }
  if (mergeQueue.value.length >= MAX_MERGE_FILES) {
    toast.error(`最多支持合并 ${MAX_MERGE_FILES} 份 PDF。`);
    return;
  }
  mergeQueue.value = [
    ...mergeQueue.value,
    {
      id: nextItemId++,
      filename: props.currentFilename,
      bytes: props.currentBytes,
      fromCurrent: true,
    },
  ];
}

async function handlePickMergeFiles(event: Event) {
  const input = event.target as HTMLInputElement;
  const files = Array.from(input.files ?? []);
  input.value = "";
  if (!files.length || reading.value || props.busy || !props.mergeOpen) return;
  const session = mergeSession;
  reading.value = true;
  try {
    for (const file of files) {
      if (mergeQueue.value.length >= MAX_MERGE_FILES) {
        toast.error(`最多合并 ${MAX_MERGE_FILES} 份 PDF，已忽略超出部分。`);
        break;
      }
      if (!file.name.toLowerCase().endsWith(".pdf") && file.type !== "application/pdf") {
        toast.error(`已跳过非 PDF 文件：${file.name}`);
        continue;
      }
      if (!file.size || file.size + totalMergeBytes.value > MAX_TOTAL_MERGE_BYTES) {
        toast.error("已跳过空文件或会使合并总大小超过 25 MiB 的文件。");
        continue;
      }
      const bytes = new Uint8Array(await file.arrayBuffer());
      if (session !== mergeSession || !props.mergeOpen) return;
      mergeQueue.value.push({ id: nextItemId++, filename: file.name, bytes });
    }
  } catch {
    if (session === mergeSession) toast.error("无法读取所选 PDF，请重新选择。");
  } finally {
    if (session === mergeSession) reading.value = false;
  }
}

function moveItem(index: number, delta: number) {
  const nextIdx = index + delta;
  if (nextIdx < 0 || nextIdx >= mergeQueue.value.length) return;
  const copy = [...mergeQueue.value];
  const [item] = copy.splice(index, 1);
  if (!item) return;
  copy.splice(nextIdx, 0, item);
  mergeQueue.value = copy;
}

function removeItem(id: number) {
  mergeQueue.value = mergeQueue.value.filter((item) => item.id !== id);
}

function submitMerge() {
  if (
    !props.mergeOpen ||
    reading.value ||
    mergeQueue.value.length < 2 ||
    mergeOverLimit.value ||
    props.busy
  )
    return;
  emit(
    "submit-merge",
    mergeQueue.value.map((item) => ({ filename: item.filename, bytes: item.bytes })),
  );
}
</script>

<template>
  <Dialog :open="cropOpen" @update:open="emit('update:crop-open', $event)">
    <DialogContent
      class="flex max-h-[85dvh] max-w-[min(28rem,calc(100%-2rem))] flex-col overflow-hidden p-0"
    >
      <div
        class="flex shrink-0 items-start justify-between gap-3 border-b border-foreground/[0.06] px-6 py-4"
      >
        <div class="flex min-w-0 items-center gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-primary/10 text-primary"
          >
            <Crop class="size-4.5" aria-hidden="true" />
          </div>
          <div class="min-w-0">
            <DialogTitle class="text-[16px] font-semibold tracking-[-0.015em] text-foreground">
              裁剪页面边距 (CropBox)
            </DialogTitle>
            <DialogDescription class="mt-0.5 text-[12px] leading-relaxed text-muted-foreground">
              向内收缩指定磅值（1 inch = 72 pt），保留最小安全尺寸 ≥ 36 pt。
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

      <div
        class="min-h-0 flex-1 space-y-4 overflow-y-auto overscroll-contain px-6 py-4 text-[13px]"
      >
        <div
          class="grid grid-cols-2 gap-3 text-[12px] [&_input]:min-w-0 max-sm:[&_input]:h-11 max-sm:[&_input]:text-base"
        >
          <label class="grid gap-1.5">
            <span class="text-muted-foreground">上边距 (pt)</span>
            <input
              v-model.number="top"
              type="number"
              min="0"
              step="1"
              class="h-8.5 rounded-sm border border-input bg-card px-2.5 font-mono tabular-nums transition-[border-color] duration-150 focus:border-ring focus:outline-none"
            />
          </label>
          <label class="grid gap-1.5">
            <span class="text-muted-foreground">下边距 (pt)</span>
            <input
              v-model.number="bottom"
              type="number"
              min="0"
              step="1"
              class="h-8.5 rounded-sm border border-input bg-card px-2.5 font-mono tabular-nums transition-[border-color] duration-150 focus:border-ring focus:outline-none"
            />
          </label>
          <label class="grid gap-1.5">
            <span class="text-muted-foreground">左边距 (pt)</span>
            <input
              v-model.number="left"
              type="number"
              min="0"
              step="1"
              class="h-8.5 rounded-sm border border-input bg-card px-2.5 font-mono tabular-nums transition-[border-color] duration-150 focus:border-ring focus:outline-none"
            />
          </label>
          <label class="grid gap-1.5">
            <span class="text-muted-foreground">右边距 (pt)</span>
            <input
              v-model.number="right"
              type="number"
              min="0"
              step="1"
              class="h-8.5 rounded-sm border border-input bg-card px-2.5 font-mono tabular-nums transition-[border-color] duration-150 focus:border-ring focus:outline-none"
            />
          </label>
        </div>

        <div class="flex flex-wrap items-center gap-4 text-[12px]">
          <label
            class="inline-flex items-center gap-1.5"
            :class="selectedPages.length === 0 ? 'cursor-not-allowed opacity-50' : 'cursor-pointer'"
          >
            <input
              v-model="cropScope"
              type="radio"
              value="selected"
              :disabled="selectedPages.length === 0"
              class="accent-primary"
            />
            仅选中页 ({{ selectedPages.length }})
          </label>
          <label class="inline-flex cursor-pointer items-center gap-1.5">
            <input v-model="cropScope" type="radio" value="all" class="accent-primary" />
            全部 {{ pageCount }} 页
          </label>
        </div>
      </div>

      <div
        class="flex shrink-0 items-center justify-end gap-2.5 border-t border-foreground/[0.06] bg-background/50 px-6 py-3.5"
      >
        <Button type="button" variant="outline" size="sm" @click="emit('update:crop-open', false)">
          取消
        </Button>
        <Button
          type="button"
          variant="default"
          size="sm"
          :disabled="busy || !hasCropMargin"
          @click="submitCrop"
        >
          <LoaderCircle v-if="busy" class="size-3.5 animate-spin" />
          执行裁剪
        </Button>
      </div>
    </DialogContent>
  </Dialog>

  <Dialog :open="mergeOpen" @update:open="emit('update:merge-open', $event)">
    <DialogContent
      class="flex max-h-[85dvh] max-w-[min(34rem,calc(100%-2rem))] flex-col overflow-hidden p-0"
    >
      <div
        class="flex shrink-0 items-start justify-between gap-3 border-b border-foreground/[0.06] px-6 py-4"
      >
        <div class="flex min-w-0 items-center gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-primary/10 text-primary"
          >
            <Layers class="size-4.5" aria-hidden="true" />
          </div>
          <div class="min-w-0">
            <DialogTitle class="text-[16px] font-semibold tracking-[-0.015em] text-foreground">
              无状态合并多份 PDF
            </DialogTitle>
            <DialogDescription class="mt-0.5 text-[12px] leading-relaxed text-muted-foreground">
              按顺序合并 2～10 份本地 PDF（总计 ≤ 25 MiB / 150 页），结果直接载入内存。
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

      <input
        ref="mergeInput"
        type="file"
        multiple
        accept="application/pdf,.pdf"
        class="sr-only"
        @change="handlePickMergeFiles"
      />

      <div
        class="min-h-0 flex-1 space-y-3 overflow-y-auto overscroll-contain px-6 py-4 [scrollbar-gutter:stable]"
      >
        <div class="flex flex-wrap items-center gap-1.5">
          <Button
            type="button"
            variant="outline"
            size="xs"
            :disabled="reading || busy"
            @click="mergeInput?.click()"
          >
            <Plus class="size-3" />
            添加本地 PDF
          </Button>
          <Button
            v-if="currentBytes && currentFilename"
            type="button"
            variant="outline"
            size="xs"
            :disabled="reading || busy"
            @click="appendCurrentDocument"
          >
            加入当前文档
          </Button>
          <span
            class="ml-auto font-mono text-[11px] tabular-nums"
            :class="mergeOverLimit ? 'font-semibold text-destructive' : 'text-muted-foreground'"
          >
            {{ mergeQueue.length }} 份 · {{ formatBytes(totalMergeBytes) }} / 25 MiB
          </span>
        </div>

        <div
          class="grid grid-cols-1 max-h-60 gap-1.5 overflow-y-auto rounded-[11px] border border-foreground/[0.08] bg-background/70 p-2.5"
        >
          <p
            v-if="mergeQueue.length === 0"
            class="py-6 text-center text-[12px] text-muted-foreground"
          >
            请添加至少 2 份 PDF 文件
          </p>
          <div
            v-for="(item, index) in mergeQueue"
            :key="item.id"
            class="flex items-center justify-between gap-2 rounded-sm border border-foreground/[0.06] bg-card px-3 py-2 text-[12px]"
          >
            <div class="min-w-0 flex-1">
              <div class="flex items-center gap-1.5">
                <span class="font-mono text-[11px] tabular-nums text-muted-foreground">
                  #{{ index + 1 }}
                </span>
                <span class="truncate font-semibold text-foreground">{{ item.filename }}</span>
                <span
                  v-if="item.fromCurrent"
                  class="shrink-0 rounded-full border border-primary/25 bg-primary/10 px-1.5 py-0.5 text-[10px] text-primary"
                >
                  当前
                </span>
              </div>
              <span class="font-mono text-[10px] tabular-nums text-muted-foreground">
                {{ formatBytes(item.bytes.byteLength) }}
              </span>
            </div>
            <div class="flex shrink-0 items-center gap-0.5">
              <button
                type="button"
                :disabled="index === 0"
                class="inline-flex size-6 items-center justify-center rounded-[6px] text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted active:scale-[0.94] motion-reduce:active:scale-100 disabled:pointer-events-none disabled:opacity-35"
                title="上移"
                @click="moveItem(index, -1)"
              >
                <ArrowUp class="size-3.5" />
              </button>
              <button
                type="button"
                :disabled="index === mergeQueue.length - 1"
                class="inline-flex size-6 items-center justify-center rounded-[6px] text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted active:scale-[0.94] motion-reduce:active:scale-100 disabled:pointer-events-none disabled:opacity-35"
                title="下移"
                @click="moveItem(index, 1)"
              >
                <ArrowDown class="size-3.5" />
              </button>
              <button
                type="button"
                class="inline-flex size-6 items-center justify-center rounded-[6px] text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-destructive/10 hover:text-destructive active:scale-[0.94] motion-reduce:active:scale-100"
                title="移除"
                @click="removeItem(item.id)"
              >
                <Trash2 class="size-3.5" />
              </button>
            </div>
          </div>
        </div>
      </div>

      <div
        class="flex shrink-0 items-center justify-end gap-2.5 border-t border-foreground/[0.06] bg-background/50 px-6 py-3.5"
      >
        <Button type="button" variant="outline" size="sm" @click="emit('update:merge-open', false)">
          取消
        </Button>
        <Button
          type="button"
          variant="default"
          size="sm"
          :disabled="busy || reading || mergeQueue.length < 2 || mergeOverLimit"
          @click="submitMerge"
        >
          <LoaderCircle v-if="busy" class="size-3.5 animate-spin" />
          {{ reading ? "正在读取…" : busy ? "正在合并…" : "合并并预览" }}
        </Button>
      </div>
    </DialogContent>
  </Dialog>
</template>
