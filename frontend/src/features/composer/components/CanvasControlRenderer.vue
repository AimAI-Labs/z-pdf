<script setup lang="ts">
import CanvasStaticText from "./CanvasStaticText.vue";
import { fontStack } from "../composerFonts";
import { patchRow, rowKey } from "../inspectorRows";
import { labelText, normalizeControlFontSize } from "../controlFactory";
import type { BlockField, BlockText, CanvasControl } from "../types";

const props = defineProps<{
  item: CanvasControl;
  zoom: number;
}>();

const emit = defineEmits<{ update: [patch: Partial<CanvasControl>] }>();

function updateBlockText(index: number, text: string) {
  emit("update", { blockTexts: patchRow(props.item.blockTexts ?? [], index, { text }) });
}

function displayFontSize(fallback: number): number {
  return normalizeControlFontSize(props.item.fontSize, fallback, props.item.height);
}

function blockTextStyle(bt: BlockText) {
  const fontSize = normalizeControlFontSize(bt.fontSize, 10.5, bt.height);
  return {
    left: `${bt.x * props.zoom}px`,
    top: `${bt.y * props.zoom}px`,
    width: `${bt.width * props.zoom}px`,
    height: `${bt.height * props.zoom}px`,
    fontSize: `${fontSize * props.zoom}px`,
    fontFamily: fontStack(bt.fontFamily ?? props.item.fontFamily),
    fontWeight: bt.bold ? 600 : 400,
  };
}

function blockFieldStyle(bf: BlockField) {
  const fontSize = normalizeControlFontSize(bf.fontSize, 10.5, bf.height);
  return {
    left: `${bf.x * props.zoom}px`,
    top: `${bf.y * props.zoom}px`,
    width: `${bf.width * props.zoom}px`,
    height: `${bf.height * props.zoom}px`,
    fontSize: `${fontSize * props.zoom}px`,
  };
}

function blockFieldPlaceholder(bf: BlockField): string {
  if (typeof bf.defaultValue === "string" && bf.defaultValue) {
    return bf.defaultValue;
  }
  return bf.placeholder || bf.label || (bf.kind === "DATE" ? "YYYY-MM-DD" : "");
}

function textFieldPreviewText(): string {
  const { item } = props;
  if (typeof item.defaultValue === "string" && item.defaultValue) {
    return item.defaultValue;
  }
  if (item.placeholder) {
    return item.placeholder;
  }
  const noOuterLabel = !item.labelPosition || item.labelPosition === "NONE";
  if (noOuterLabel && item.label) {
    return item.label;
  }
  if (item.kind === "DATE") {
    return "YYYY-MM-DD";
  }
  if (noOuterLabel && item.name) {
    return item.name;
  }
  return "";
}
</script>

<template>
  <CanvasStaticText
    v-if="item.kind === 'LABEL'"
    :text="labelText(item)"
    :align="item.align"
    :style="{
      fontFamily: fontStack(item.fontFamily),
      fontSize: `${displayFontSize(12) * zoom}px`,
      fontWeight: item.bold ? 600 : 400,
    }"
    class="size-full bg-white leading-none"
    @update="emit('update', { defaultValue: $event })"
  />

  <div v-else-if="item.kind === 'DIVIDER'" class="flex h-full w-full items-center">
    <div class="h-px w-full bg-[#d2d2d7]" />
  </div>

  <div
    v-else-if="item.kind === 'TABLE_BLOCK'"
    class="relative h-full w-full overflow-hidden bg-white/95 box-border"
    :style="{
      fontFamily: fontStack(item.fontFamily),
      border:
        (item.borderWidth ?? 0.75) > 0
          ? `${Math.max(0.75, (item.borderWidth ?? 0.75) * zoom)}px solid #333333`
          : '1px dashed #d2d2d7',
    }"
  >
    <svg
      v-if="item.blockLines?.length"
      class="pointer-events-none absolute inset-0 size-full"
      aria-hidden="true"
    >
      <line
        v-for="(bl, idx) in item.blockLines"
        :key="`bl-${idx}`"
        :x1="bl.x1 * zoom"
        :y1="bl.y1 * zoom"
        :x2="bl.x2 * zoom"
        :y2="bl.y2 * zoom"
        stroke="#333333"
        :stroke-width="Math.max(0.75, (bl.lineWidth ?? 0.75) * zoom)"
      />
    </svg>

    <CanvasStaticText
      v-for="(bt, idx) in item.blockTexts ?? []"
      :key="rowKey(bt)"
      :text="bt.text"
      :align="bt.align"
      :style="blockTextStyle(bt)"
      class="absolute"
      @update="updateBlockText(idx, $event)"
    />

    <div
      v-for="(bf, idx) in item.blockFields ?? []"
      :key="`bf-${idx}`"
      :style="blockFieldStyle(bf)"
      class="pointer-events-none absolute overflow-hidden"
    >
      <div
        v-if="bf.kind === 'CHECKBOX'"
        class="flex h-full w-full items-center text-[#1d1d1f]"
        :class="bf.width <= 18 ? 'justify-center' : 'gap-1 px-0.5'"
      >
        <span
          class="flex shrink-0 items-center justify-center rounded-[2px] border border-[#333333] bg-[#fafafc]/90"
          :style="{
            width: `${Math.min(12, bf.width, bf.height) * zoom}px`,
            height: `${Math.min(12, bf.width, bf.height) * zoom}px`,
          }"
        >
          <span v-if="bf.defaultValue === true" class="text-[9px] font-bold text-primary">✓</span>
        </span>
        <span v-if="bf.width > 18" class="truncate">{{ bf.placeholder || bf.label }}</span>
      </div>

      <div
        v-else-if="bf.kind === 'SIGNATURE'"
        class="flex h-full w-full items-center justify-center rounded-[2px] border border-dashed border-[#0066cc] bg-[#f5f9ff]/85 px-1 text-[#6e6e73]"
      >
        <span class="truncate">{{ bf.placeholder || bf.label || "签章处" }}</span>
      </div>

      <div
        v-else
        :class="[
          'flex h-full w-full rounded-[2px] border border-[#d2d2d7] bg-[#fafafc]/85 px-1',
          bf.kind === 'TEXTAREA' ? 'items-start py-0.5' : 'items-center',
        ]"
      >
        <span
          :class="[
            'truncate w-full',
            typeof bf.defaultValue === 'string' && bf.defaultValue
              ? 'text-[#1d1d1f]'
              : 'text-[#9e9ea6]',
          ]"
        >
          {{ blockFieldPlaceholder(bf) }}
        </span>
      </div>
    </div>
  </div>

  <div
    v-else
    :style="{ fontFamily: fontStack(item.fontFamily) }"
    :class="[
      'flex h-full w-full overflow-hidden',
      item.labelPosition === 'TOP'
        ? 'flex-col gap-0.5'
        : item.labelPosition === 'LEFT'
          ? 'flex-row items-center gap-1.5'
          : 'flex-row items-stretch',
    ]"
  >
    <span
      v-if="
        item.kind !== 'CHECKBOX' &&
        item.labelPosition &&
        item.labelPosition !== 'NONE' &&
        item.label
      "
      :style="
        item.labelPosition === 'LEFT' && item.labelWidth
          ? { width: `${item.labelWidth * zoom}px`, fontSize: `${9.5 * zoom}px` }
          : { fontSize: `${9.5 * zoom}px` }
      "
      class="shrink-0 truncate leading-tight text-[#1d1d1f]"
    >
      {{ item.label }}
      <span v-if="item.required" class="text-destructive">*</span>
    </span>

    <div
      v-if="item.kind === 'CHECKBOX'"
      class="flex min-w-0 flex-1 items-center text-[#1d1d1f]"
      :class="item.height > 17 && 'gap-1.5 px-0.5'"
      :style="{
        fontSize: `${Math.min(displayFontSize(10.5), 12) * zoom}px`,
        gap: item.height <= 17 ? `${2 * zoom}px` : undefined,
      }"
    >
      <span
        class="flex shrink-0 items-center justify-center rounded-[2px] border border-[#b8b8bf] bg-[#fafafc]/90"
        :style="{
          width: `${Math.min(14, item.height) * zoom}px`,
          height: `${Math.min(14, item.height) * zoom}px`,
        }"
      >
        <span v-if="item.defaultValue === true" class="text-[10px] font-bold text-primary">✓</span>
      </span>
      <span class="truncate">{{ item.placeholder || item.label }}</span>
    </div>

    <div
      v-else-if="item.kind === 'RADIO'"
      :class="[
        'flex min-w-0 flex-1 gap-2 overflow-hidden px-0.5 text-[#1d1d1f]',
        item.radioDirection === 'vertical'
          ? 'flex-col justify-center gap-0.5'
          : 'flex-row items-center',
      ]"
      :style="{ fontSize: `${Math.min(displayFontSize(10), 11) * zoom}px` }"
    >
      <div
        v-for="(opt, idx) in item.options?.length
          ? item.options
          : [
              { value: '1', label: '选项一' },
              { value: '2', label: '选项二' },
            ]"
        :key="idx"
        class="flex min-w-0 items-center gap-1"
      >
        <span
          class="flex shrink-0 items-center justify-center rounded-full border border-[#b8b8bf] bg-[#fafafc]/90"
          :style="{ width: `${11 * zoom}px`, height: `${11 * zoom}px` }"
        >
          <span
            v-if="item.defaultValue === opt.value || item.defaultValue === opt.label"
            class="size-1.5 rounded-full bg-primary"
          />
        </span>
        <span class="truncate">{{ opt.label }}</span>
      </div>
    </div>

    <div
      v-else-if="item.kind === 'SIGNATURE'"
      class="flex min-h-0 min-w-0 flex-1 items-center justify-center rounded-[2px] border border-dashed border-[#0066cc] bg-[#f5f9ff]/85 px-2 text-center text-[#6e6e73]"
      :style="{ fontSize: `${Math.min(displayFontSize(10.5), 11) * zoom}px` }"
    >
      <span class="truncate">{{ item.placeholder || item.label || "签章域" }}</span>
    </div>

    <div
      v-else-if="item.kind === 'SELECT'"
      class="flex min-h-0 min-w-0 flex-1 items-center justify-between rounded-[2px] border border-[#d2d2d7] bg-[#fafafc]/90 px-1.5 text-[#1d1d1f]"
      :style="{ fontSize: `${displayFontSize(10.5) * zoom}px` }"
    >
      <span class="truncate">
        {{
          item.options?.find((o) => o.value === item.defaultValue || o.label === item.defaultValue)
            ?.label ||
          item.options?.[0]?.label ||
          ((!item.labelPosition || item.labelPosition === "NONE") && item.label) ||
          "请选择"
        }}
      </span>
      <span class="ml-1 text-[9px] text-muted-foreground">▾</span>
    </div>

    <div
      v-else
      :class="[
        'flex min-h-0 min-w-0 flex-1 rounded-[2px] border border-[#d2d2d7] bg-[#fafafc]/88 px-1.5 py-0.5 text-[#1d1d1f]',
        item.kind === 'TEXTAREA' ? 'items-start' : 'items-center',
      ]"
      :style="{ fontSize: `${displayFontSize(10.5) * zoom}px` }"
    >
      <span
        :class="[
          'truncate w-full',
          typeof item.defaultValue === 'string' && item.defaultValue
            ? 'text-[#1d1d1f]'
            : 'text-[#9e9ea6]',
          item.align === 'CENTER'
            ? 'text-center'
            : item.align === 'RIGHT'
              ? 'text-right'
              : 'text-left',
        ]"
      >
        {{ textFieldPreviewText() }}
      </span>
    </div>
  </div>
</template>
