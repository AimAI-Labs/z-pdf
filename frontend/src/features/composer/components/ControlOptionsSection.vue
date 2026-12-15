<script setup lang="ts">
import { Plus, Trash2 } from "@lucide/vue";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";
import { FIELD_CLASS, SECTION_TITLE_CLASS } from "../composerUi";
import type { CanvasControl, ControlOption } from "../types";

const props = defineProps<{
  item: CanvasControl;
}>();

const emit = defineEmits<{
  update: [instanceId: string, patch: Partial<CanvasControl>];
}>();

const optionKeys = new WeakMap<ControlOption, string>();
let optionSeq = 0;

function stableOptionKey(opt: ControlOption): string {
  let key = optionKeys.get(opt);
  if (!key) {
    optionSeq += 1;
    key = `opt-${optionSeq}`;
    optionKeys.set(opt, key);
  }
  return key;
}

function updateOption(index: number, key: "value" | "label", val: string) {
  const next: ControlOption[] = (props.item.options ?? []).map((opt, idx) => {
    if (idx !== index) return opt;
    const updated = { ...opt, [key]: val };
    const existing = optionKeys.get(opt);
    if (existing) optionKeys.set(updated, existing);
    return updated;
  });
  emit("update", props.item.instanceId, { options: next });
}

function addOption() {
  const current = props.item.options ?? [];
  const nextIdx = current.length + 1;
  emit("update", props.item.instanceId, {
    options: [...current, { value: `opt_${nextIdx}`, label: `选项 ${nextIdx}` }],
  });
}

function removeOption(index: number) {
  const current = props.item.options ?? [];
  if (current.length <= 1) return;
  emit("update", props.item.instanceId, {
    options: current.filter((_, idx) => idx !== index),
  });
}
</script>

<template>
  <section class="space-y-3 border-t border-foreground/[0.06] pt-5">
    <div class="flex items-center justify-between gap-2">
      <h3 :class="SECTION_TITLE_CLASS">选项配置</h3>
      <Button
        type="button"
        variant="ghost"
        size="xs"
        class="rounded-full text-primary hover:bg-primary/[0.07] hover:text-primary"
        @click="addOption"
      >
        <Plus class="size-3.5" />
        添加选项
      </Button>
    </div>
    <div class="space-y-2">
      <div
        v-for="(opt, idx) in item.options ?? []"
        :key="stableOptionKey(opt)"
        class="flex items-center gap-1.5"
      >
        <input
          :value="opt.label"
          type="text"
          aria-label="选项显示文字"
          placeholder="显示名"
          :class="cn(FIELD_CLASS, 'h-8 min-w-0 flex-1 px-2.5 text-[12px]')"
          @input="updateOption(idx, 'label', ($event.target as HTMLInputElement).value)"
        />
        <input
          :value="opt.value"
          type="text"
          aria-label="选项导出值"
          placeholder="导出值"
          :class="cn(FIELD_CLASS, 'h-8 w-20 px-2.5 font-mono text-[11px]')"
          @input="updateOption(idx, 'value', ($event.target as HTMLInputElement).value)"
        />
        <button
          type="button"
          class="flex size-7 shrink-0 items-center justify-center rounded-full text-muted-foreground transition-colors duration-150 hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-35"
          :disabled="(item.options?.length ?? 0) <= 1"
          aria-label="删除选项"
          @click="removeOption(idx)"
        >
          <Trash2 class="size-3.5" />
        </button>
      </div>
    </div>
  </section>
</template>
