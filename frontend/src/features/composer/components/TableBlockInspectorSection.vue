<script setup lang="ts">
import { Trash2 } from "@lucide/vue";
import type { BlockField, BlockText, CanvasControl } from "../types";
import ControlKindBadge from "./ControlKindBadge.vue";

const props = defineProps<{
  item: CanvasControl;
}>();

const emit = defineEmits<{
  update: [instanceId: string, patch: Partial<CanvasControl>];
}>();

const rowKeys = new WeakMap<object, string>();
let keySeq = 0;

function stableKey(obj: object): string {
  let key = rowKeys.get(obj);
  if (!key) {
    keySeq += 1;
    key = `row-${keySeq}`;
    rowKeys.set(obj, key);
  }
  return key;
}

function preserveKey<T extends object>(prev: T, next: T): T {
  const existing = rowKeys.get(prev);
  if (existing) rowKeys.set(next, existing);
  return next;
}

function updateBorderWidth(raw: string) {
  const num = Number.parseFloat(raw);
  if (!Number.isFinite(num)) return;
  emit("update", props.item.instanceId, { borderWidth: Math.max(0, Math.min(num, 4)) });
}

function updateBlockText(index: number, patch: Partial<BlockText>) {
  const next = (props.item.blockTexts ?? []).map((bt, idx) =>
    idx === index ? preserveKey(bt, { ...bt, ...patch }) : bt,
  );
  emit("update", props.item.instanceId, { blockTexts: next });
}

function removeBlockText(index: number) {
  emit("update", props.item.instanceId, {
    blockTexts: (props.item.blockTexts ?? []).filter((_, idx) => idx !== index),
  });
}

function updateBlockField(index: number, patch: Partial<BlockField>) {
  const next = (props.item.blockFields ?? []).map((bf, idx) =>
    idx === index ? preserveKey(bf, { ...bf, ...patch }) : bf,
  );
  emit("update", props.item.instanceId, { blockFields: next });
}

function removeBlockField(index: number) {
  emit("update", props.item.instanceId, {
    blockFields: (props.item.blockFields ?? []).filter((_, idx) => idx !== index),
  });
}
</script>

<template>
  <section class="space-y-4 border-t border-foreground/[0.06] pt-4">
    <div class="space-y-1">
      <label for="insp-border-w" class="block text-[12px] font-medium text-foreground">
        外边框线宽 (pt)
      </label>
      <input
        id="insp-border-w"
        :value="item.borderWidth ?? 0.75"
        type="number"
        min="0"
        max="4"
        step="0.25"
        class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] tabular-nums focus-visible:outline-2 focus-visible:outline-ring"
        @change="updateBorderWidth(($event.target as HTMLInputElement).value)"
      />
    </div>

    <div class="space-y-2">
      <h3 class="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
        格内静态文字 ({{ item.blockTexts?.length ?? 0 }})
      </h3>
      <p v-if="!item.blockTexts?.length" class="text-[12px] text-muted-foreground">
        当前区块暂无静态文本。
      </p>
      <div v-else class="space-y-1.5">
        <div
          v-for="(bt, idx) in item.blockTexts"
          :key="stableKey(bt)"
          class="flex items-center gap-1.5"
        >
          <input
            :value="bt.text"
            type="text"
            aria-label="格内文字内容"
            class="h-7 min-w-0 flex-1 rounded-sm border border-input bg-background px-2 text-[12px]"
            @input="updateBlockText(idx, { text: ($event.target as HTMLInputElement).value })"
          />
          <button
            type="button"
            class="flex size-7 shrink-0 items-center justify-center rounded-sm text-muted-foreground hover:bg-destructive/10 hover:text-destructive"
            aria-label="删除此行文字"
            @click="removeBlockText(idx)"
          >
            <Trash2 class="size-3.5" />
          </button>
        </div>
      </div>
    </div>

    <div class="space-y-2">
      <h3 class="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
        格内填报项 ({{ item.blockFields?.length ?? 0 }})
      </h3>
      <p v-if="!item.blockFields?.length" class="text-[12px] text-muted-foreground">
        当前区块暂无交互填报项。
      </p>
      <div v-else class="space-y-2">
        <div
          v-for="(bf, idx) in item.blockFields"
          :key="stableKey(bf)"
          class="space-y-1.5 rounded-sm border border-border bg-background/60 p-2"
        >
          <div class="flex items-center justify-between gap-1.5">
            <ControlKindBadge :kind="bf.kind" />
            <button
              type="button"
              class="flex size-6 shrink-0 items-center justify-center rounded-sm text-muted-foreground hover:bg-destructive/10 hover:text-destructive"
              aria-label="删除填报项"
              @click="removeBlockField(idx)"
            >
              <Trash2 class="size-3" />
            </button>
          </div>
          <input
            :value="bf.label"
            type="text"
            aria-label="填报项标签"
            placeholder="显示标签"
            class="h-7 w-full rounded-sm border border-input bg-background px-2 text-[12px]"
            @input="updateBlockField(idx, { label: ($event.target as HTMLInputElement).value })"
          />
          <input
            :value="bf.name"
            type="text"
            aria-label="填报项字段名"
            placeholder="AcroForm 字段名"
            class="h-7 w-full rounded-sm border border-input bg-background px-2 font-mono text-[11px]"
            @input="updateBlockField(idx, { name: ($event.target as HTMLInputElement).value })"
          />
        </div>
      </div>
    </div>
  </section>
</template>
