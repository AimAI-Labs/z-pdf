<script setup lang="ts">
import { Trash2 } from "@lucide/vue";
import { cn } from "@/lib/utils";
import { FIELD_CLASS, FIELD_LABEL_CLASS, SECTION_TITLE_CLASS } from "../composerUi";
import { FONT_OPTIONS, type FontFamily } from "../composerFonts";
import ComposerSelect from "./ComposerSelect.vue";
import { patchRow, rowKey } from "../inspectorRows";
import type { BlockField, BlockText, CanvasControl } from "../types";
import ControlKindBadge from "./ControlKindBadge.vue";

const props = defineProps<{
  item: CanvasControl;
}>();

const emit = defineEmits<{
  update: [instanceId: string, patch: Partial<CanvasControl>];
}>();

const textFonts = [{ value: "INHERIT", label: "跟随表格" }, ...FONT_OPTIONS];

function updateBorderWidth(raw: string) {
  const num = Number.parseFloat(raw);
  if (!Number.isFinite(num)) return;
  emit("update", props.item.instanceId, { borderWidth: Math.max(0, Math.min(num, 4)) });
}

function updateBlockText(index: number, patch: Partial<BlockText>) {
  const next = patchRow(props.item.blockTexts ?? [], index, patch);
  emit("update", props.item.instanceId, { blockTexts: next });
}

function removeBlockText(index: number) {
  emit("update", props.item.instanceId, {
    blockTexts: (props.item.blockTexts ?? []).filter((_, idx) => idx !== index),
  });
}

function updateBlockField(index: number, patch: Partial<BlockField>) {
  const next = patchRow(props.item.blockFields ?? [], index, patch);
  emit("update", props.item.instanceId, { blockFields: next });
}

function removeBlockField(index: number) {
  emit("update", props.item.instanceId, {
    blockFields: (props.item.blockFields ?? []).filter((_, idx) => idx !== index),
  });
}
</script>

<template>
  <section class="space-y-2.5 border-t border-foreground/[0.06] pt-2.5">
    <div class="space-y-1">
      <label for="insp-border-w" :class="FIELD_LABEL_CLASS">外边框线宽 (pt)</label>
      <input
        id="insp-border-w"
        :value="item.borderWidth ?? 0.75"
        type="number"
        min="0"
        max="4"
        step="0.25"
        :class="FIELD_CLASS"
        @change="updateBorderWidth(($event.target as HTMLInputElement).value)"
      />
    </div>

    <div class="space-y-1.5">
      <h3 :class="SECTION_TITLE_CLASS">格内静态文字 ({{ item.blockTexts?.length ?? 0 }})</h3>
      <p v-if="!item.blockTexts?.length" class="text-[11px] text-muted-foreground">
        当前区块暂无静态文本。
      </p>
      <div v-else class="space-y-1.5">
        <div
          v-for="(bt, idx) in item.blockTexts"
          :key="rowKey(bt)"
          class="flex items-center gap-1.5"
        >
          <input
            :value="bt.text"
            type="text"
            aria-label="格内文字内容"
            :class="cn(FIELD_CLASS, 'h-7.5 flex-1 min-w-0 px-2 text-[12px]')"
            @input="updateBlockText(idx, { text: ($event.target as HTMLInputElement).value })"
          />
          <ComposerSelect
            :model-value="bt.fontFamily ?? 'INHERIT'"
            :options="textFonts"
            aria-label="格内文字字体"
            variant="capsule"
            class="max-w-24 shrink-0"
            @update:model-value="
              updateBlockText(idx, {
                fontFamily: $event === 'INHERIT' ? undefined : ($event as FontFamily),
              })
            "
          />
          <button
            type="button"
            class="flex size-6 shrink-0 items-center justify-center rounded-[6px] text-muted-foreground transition-colors duration-150 hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-ring"
            aria-label="删除此行文字"
            @click="removeBlockText(idx)"
          >
            <Trash2 class="size-3" />
          </button>
        </div>
      </div>
    </div>

    <div class="space-y-1.5">
      <h3 :class="SECTION_TITLE_CLASS">格内填报项 ({{ item.blockFields?.length ?? 0 }})</h3>
      <p v-if="!item.blockFields?.length" class="text-[11px] text-muted-foreground">
        当前区块暂无交互填报项。
      </p>
      <div v-else class="space-y-1.5">
        <div
          v-for="(bf, idx) in item.blockFields"
          :key="rowKey(bf)"
          class="space-y-1.5 rounded-sm border border-foreground/[0.08] bg-background p-2"
        >
          <div class="flex items-center justify-between gap-1.5">
            <ControlKindBadge :kind="bf.kind" />
            <button
              type="button"
              class="flex size-6 shrink-0 items-center justify-center rounded-[6px] text-muted-foreground transition-colors duration-150 hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-ring"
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
            :class="cn(FIELD_CLASS, 'h-7.5 w-full px-2 text-[12px]')"
            @input="updateBlockField(idx, { label: ($event.target as HTMLInputElement).value })"
          />
          <input
            :value="bf.name"
            type="text"
            aria-label="填报项字段名"
            placeholder="AcroForm 字段名"
            :class="cn(FIELD_CLASS, 'h-7.5 w-full px-2 font-mono text-[11px]')"
            @input="updateBlockField(idx, { name: ($event.target as HTMLInputElement).value })"
          />
        </div>
      </div>
    </div>
  </section>
</template>
