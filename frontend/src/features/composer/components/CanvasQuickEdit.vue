<script setup lang="ts">
import { computed } from "vue";
import { Button } from "@/components/ui/button";
import { FIELD_CLASS, FIELD_HINT_LABEL_CLASS, FIELD_MONO_CLASS } from "../composerUi";
import {
  clampControlNumericPatch,
  labelText,
  MIN_CONTROL_HEIGHT,
  MIN_CONTROL_WIDTH,
} from "../controlFactory";
import type { CanvasControl } from "../types";
import ControlKindBadge from "./ControlKindBadge.vue";

const props = defineProps<{
  item: CanvasControl;
  isField: boolean;
  pageWidth: number;
  pageHeight: number;
}>();
const emit = defineEmits<{
  update: [patch: Partial<CanvasControl>];
  done: [];
}>();

const textFields = computed(() => {
  const { item } = props;
  const fields: { key: "label" | "name" | "defaultValue" | "placeholder"; label: string }[] = [];
  if (item.kind === "LABEL") {
    fields.push({ key: "defaultValue", label: "显示文本内容" });
  } else {
    if (item.kind === "CHECKBOX") fields.push({ key: "placeholder", label: "勾选说明" });
    if (item.kind === "SIGNATURE") fields.push({ key: "placeholder", label: "画布提示（不导出）" });
    fields.push({ key: "label", label: props.isField ? "显示标签" : "控件名称" });
    if (props.isField) {
      fields.push({ key: "name", label: "AcroForm 字段名" });
      if (item.kind !== "CHECKBOX" && item.kind !== "SIGNATURE") {
        fields.push({ key: "defaultValue", label: "默认值" });
      }
    }
  }
  return fields;
});

const dimensions = computed(() => {
  const fields = [
    { key: "width", label: "宽度", min: MIN_CONTROL_WIDTH, step: 1 },
    { key: "height", label: "高度", min: MIN_CONTROL_HEIGHT, step: 1 },
  ] as const;
  return props.isField || props.item.kind === "LABEL"
    ? [...fields, { key: "fontSize", label: "字号", min: 6, step: 0.5 } as const]
    : fields;
});

function updateNumber(key: "width" | "height" | "fontSize", input: HTMLInputElement) {
  const { item, pageWidth, pageHeight } = props;
  if (!Number.isFinite(input.valueAsNumber)) {
    input.value = String(item[key] ?? 10.5);
    return;
  }
  const patch = clampControlNumericPatch(item, key, input.valueAsNumber, pageWidth, pageHeight);
  input.value = String(patch[key]);
  emit("update", patch);
}
</script>

<template>
  <form class="space-y-2.5" novalidate @submit.prevent="emit('done')">
    <div class="flex items-center justify-between">
      <ControlKindBadge :kind="item.kind" full size="sm" />
      <Button type="submit" variant="default" size="xs">完成</Button>
    </div>
    <label v-for="field in textFields" :key="field.key" class="block space-y-1">
      <span :class="FIELD_HINT_LABEL_CLASS">{{ field.label }}</span>
      <input
        type="text"
        :class="field.key === 'name' ? FIELD_MONO_CLASS : FIELD_CLASS"
        :value="item.kind === 'LABEL' ? labelText(item) : (item[field.key] ?? '')"
        @input="emit('update', { [field.key]: ($event.target as HTMLInputElement).value })"
      />
    </label>
    <label v-if="item.kind === 'CHECKBOX'" class="flex items-center gap-1.5 text-[12px]">
      <input
        type="checkbox"
        class="size-3.5 accent-primary"
        :checked="item.defaultValue === true"
        @change="emit('update', { defaultValue: ($event.target as HTMLInputElement).checked })"
      />
      默认勾选
    </label>
    <div class="flex gap-1.5">
      <label v-for="field in dimensions" :key="field.key" class="min-w-0 flex-1 space-y-1">
        <span :class="FIELD_HINT_LABEL_CLASS">{{ field.label }} (pt)</span>
        <input
          type="number"
          :class="[FIELD_CLASS, 'px-2! font-mono text-[11px] tabular-nums']"
          :min="field.min"
          :max="field.key === 'fontSize' ? 48 : undefined"
          :step="field.step"
          :value="item[field.key] ?? 10.5"
          @change="updateNumber(field.key, $event.target as HTMLInputElement)"
        />
      </label>
    </div>
  </form>
</template>
