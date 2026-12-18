<script setup lang="ts">
import { nextTick, ref, useTemplateRef } from "vue";
import type { TextAlign } from "../types";

const props = defineProps<{ text: string; align?: TextAlign }>();
const emit = defineEmits<{ update: [text: string] }>();
const input = useTemplateRef<HTMLInputElement>("input");
const draft = ref<string | null>(null);

async function edit() {
  if (draft.value !== null) return;
  draft.value = props.text;
  await nextTick();
  input.value?.focus();
  input.value?.select();
}

function finish() {
  if (draft.value !== null && draft.value !== props.text) emit("update", draft.value);
  draft.value = null;
}

function handleKey(event: KeyboardEvent) {
  if (event.isComposing) return;
  if (event.key === "Escape") draft.value = null;
  else if (event.key === "Enter") input.value?.blur();
}
</script>

<template>
  <div
    class="flex items-center overflow-hidden text-[#1d1d1f]"
    :class="align === 'CENTER' ? 'text-center' : align === 'RIGHT' ? 'text-right' : 'text-left'"
    title="双击编辑文字"
    @dblclick.stop="edit"
  >
    <input
      v-if="draft !== null"
      ref="input"
      v-model="draft"
      type="text"
      aria-label="编辑静态文字"
      class="size-full min-w-0 cursor-text bg-white text-inherit leading-none outline-2 -outline-offset-2 outline-primary select-text [text-align:inherit]"
      @pointerdown.stop
      @keydown.stop="handleKey"
      @blur="finish"
    />
    <span v-else class="pointer-events-none w-full overflow-hidden whitespace-pre">{{ text }}</span>
  </div>
</template>
