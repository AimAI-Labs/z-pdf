<script setup lang="ts">
import { computed, type HTMLAttributes } from "vue";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { cn } from "@/lib/utils";

interface ComposerSelectOption {
  value: string;
  label: string;
}

const props = withDefaults(
  defineProps<{
    modelValue: string;
    options: readonly ComposerSelectOption[];
    variant?: "field" | "capsule";
    placeholder?: string;
    disabled?: boolean;
    id?: string;
    ariaLabel?: string;
    class?: HTMLAttributes["class"];
    contentClass?: HTMLAttributes["class"];
  }>(),
  {
    variant: "field",
    placeholder: "请选择",
    disabled: false,
  },
);

const emit = defineEmits<{
  "update:modelValue": [value: string];
}>();

const model = computed({
  get: () => props.modelValue,
  set: (value: string) => {
    if (value) emit("update:modelValue", value);
  },
});

const FIELD_TRIGGER_CLASS =
  "h-8 min-h-8 w-full rounded-sm border border-input bg-card px-2.5 text-[12px] tracking-[-0.01em] hover:border-foreground/25 hover:bg-muted/35";

const CAPSULE_TRIGGER_CLASS =
  "h-7 min-h-7 w-auto rounded-[7px] border border-transparent bg-transparent px-2 text-[12px] font-medium tracking-[-0.01em] hover:border-transparent hover:bg-foreground/[0.05]";

const triggerClass = computed(() =>
  cn(props.variant === "capsule" ? CAPSULE_TRIGGER_CLASS : FIELD_TRIGGER_CLASS, props.class),
);
</script>

<template>
  <Select v-model="model" :disabled="disabled">
    <SelectTrigger :id="id" :class="triggerClass" :aria-label="ariaLabel">
      <SelectValue :placeholder="placeholder" />
    </SelectTrigger>
    <SelectContent :class="contentClass">
      <SelectItem v-for="option in options" :key="option.value" :value="option.value">
        {{ option.label }}
      </SelectItem>
    </SelectContent>
  </Select>
</template>
