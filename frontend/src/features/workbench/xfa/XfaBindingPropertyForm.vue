<script setup lang="ts">
import { Crosshair, Undo2, X } from "@lucide/vue";
import { computed } from "vue";
import { Button } from "@/components/ui/button";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import type { XfaBindMatch, XfaBindingChange, XfaTemplateField } from "../api";
import type { EffectiveTemplateField } from "../xfaTemplateTree";

const bindMatchLabels: Record<XfaBindMatch, string> = {
  once: "按名称 (once)",
  dataRef: "数据引用 (dataRef)",
  global: "全局 (global)",
  none: "无绑定 (none)",
};

const props = defineProps<{
  item: EffectiveTemplateField;
  canEditTemplate?: boolean;
  busy?: boolean;
  locatingPath?: string;
  dataRefSuggestions: readonly { ref: string; path: string; preview: string }[];
}>();

const emit = defineEmits<{
  locate: [XfaTemplateField];
  close: [];
  "update-binding": [nodePath: string, change: XfaBindingChange | undefined];
}>();

const fieldNameError = computed(() => validateFieldName(props.item.name));

function validateFieldName(name: string): string | null {
  if (!name) return null;
  if (name.length > 256) return "名称长度不能超过 256 字符。";
  if (/[.[\]\s]/.test(name)) return "字段名不能包含句点 (.)、方括号 ([]) 或空白字符。";
  return null;
}

function commitEdit(
  patch: Partial<{
    name: string;
    bindMatch: XfaBindMatch;
    bindRef: string;
    dataPattern: string;
    defaultValue: string;
  }>,
) {
  const { item } = props;
  const original = item.original;
  const nextName = patch.name ?? item.name;
  const nextBindMatch = patch.bindMatch ?? item.bindMatch;
  const nextBindRef = nextBindMatch === "dataRef" ? (patch.bindRef ?? item.bindRef) : "";
  const nextDataPattern = nextBindMatch === "none" ? "" : (patch.dataPattern ?? item.dataPattern);
  const nextDefaultValue = patch.defaultValue ?? item.defaultValue;

  const origBindRef = original.bindRef ?? "";
  const origPattern = original.dataPattern ?? "";
  const origDefault = original.defaultValue ?? "";

  const defaultValueChanged = original.editableValue && nextDefaultValue !== origDefault;
  const sameAsOriginal =
    nextName === original.name &&
    nextBindMatch === original.bindMatch &&
    (nextBindMatch !== "dataRef" || nextBindRef.trim() === origBindRef) &&
    nextDataPattern.trim() === origPattern &&
    !defaultValueChanged;

  if (sameAsOriginal) {
    emit("update-binding", original.nodePath, undefined);
    return;
  }

  emit("update-binding", original.nodePath, {
    nodePath: original.nodePath,
    expectedName: original.name,
    name: nextName,
    bindMatch: nextBindMatch,
    bindRef: nextBindMatch === "dataRef" ? nextBindRef : null,
    dataPattern:
      nextBindMatch === "none"
        ? null
        : nextDataPattern.trim() !== ""
          ? nextDataPattern.trim()
          : origPattern !== ""
            ? ""
            : null,
    updateDefaultValue: defaultValueChanged,
    defaultValue: defaultValueChanged ? nextDefaultValue : null,
  });
}
</script>

<template>
  <div class="space-y-3 rounded-md border border-foreground/[0.08] bg-card p-3.5">
    <div class="flex items-start justify-between gap-2 border-b border-foreground/[0.06] pb-2.5">
      <div class="min-w-0 space-y-0.5">
        <p class="truncate text-[13px] font-semibold text-foreground">
          {{ item.original.caption || item.name || "未命名字段" }}
        </p>
        <p class="font-mono text-[10px] break-all text-muted-foreground">
          {{ item.original.somPath || item.name || "对象属性 · Binding" }}
        </p>
      </div>
      <div class="flex shrink-0 items-center gap-1">
        <Button
          type="button"
          variant="ghost"
          size="xs"
          :disabled="locatingPath === (item.original.somPath || item.original.name)"
          @click="emit('locate', item.original)"
        >
          <Crosshair class="size-3" />
          定位
        </Button>
        <Button
          v-if="item.modified && canEditTemplate"
          type="button"
          variant="ghost"
          size="xs"
          :disabled="busy"
          @click="emit('update-binding', item.original.nodePath, undefined)"
        >
          <Undo2 class="size-3" />
          重置
        </Button>
        <Button
          type="button"
          variant="ghost"
          size="icon"
          class="size-6"
          aria-label="收起属性面板"
          @click="emit('close')"
        >
          <X class="size-3.5" />
        </Button>
      </div>
    </div>

    <fieldset :disabled="!canEditTemplate || busy" class="m-0 space-y-2.5 border-0 p-0">
      <div class="space-y-1">
        <label
          :for="`xfa-name-${item.original.nodePath}`"
          class="block text-[11px] font-medium text-foreground"
        >
          字段名称 (Name)
        </label>
        <input
          :id="`xfa-name-${item.original.nodePath}`"
          type="text"
          :value="item.name"
          placeholder="留空表示匿名字段"
          class="h-8 w-full rounded-sm border border-input bg-background px-2.5 font-mono text-[12px] text-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring disabled:opacity-60"
          @input="commitEdit({ name: ($event.target as HTMLInputElement).value })"
        />
        <p v-if="fieldNameError" class="text-[11px] text-destructive">
          {{ fieldNameError }}
        </p>
        <p v-else-if="item.name !== item.original.name" class="text-[11px] text-muted-foreground">
          原名称：<code>{{ item.original.name || "（空）" }}</code>
        </p>
      </div>

      <div class="space-y-1">
        <label class="block text-[11px] font-medium text-foreground">
          数据绑定 (Data Binding)
        </label>
        <Select
          :model-value="item.bindMatch"
          :disabled="!canEditTemplate || busy"
          @update:model-value="(val) => commitEdit({ bindMatch: String(val) as XfaBindMatch })"
        >
          <SelectTrigger class="h-8 w-full bg-background text-[12px]">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            <SelectItem
              v-for="modeKey in ['once', 'dataRef', 'global', 'none'] as const"
              :key="modeKey"
              :value="modeKey"
              class="text-[12px]"
            >
              {{ bindMatchLabels[modeKey] }}
            </SelectItem>
          </SelectContent>
        </Select>
      </div>

      <div v-if="item.bindMatch === 'dataRef'" class="space-y-1.5">
        <label
          :for="`xfa-ref-${item.original.nodePath}`"
          class="block text-[11px] font-medium text-foreground"
        >
          数据引用路径 (Binding Ref)
        </label>
        <input
          :id="`xfa-ref-${item.original.nodePath}`"
          type="text"
          :value="item.bindRef"
          placeholder="例如 $.Header.TaxpayerName"
          class="h-8 w-full rounded-sm border border-input bg-background px-2.5 font-mono text-[12px] text-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring disabled:opacity-60"
          @input="commitEdit({ bindRef: ($event.target as HTMLInputElement).value })"
        />
        <p v-if="!item.bindRef.trim()" class="text-[11px] text-destructive">
          数据引用模式下必须填写绑定路径。
        </p>

        <div v-if="dataRefSuggestions.length > 0 && canEditTemplate" class="pt-0.5">
          <Select
            :disabled="busy"
            @update:model-value="(val) => commitEdit({ bindRef: String(val) })"
          >
            <SelectTrigger class="h-7 w-full bg-background text-[11px] text-muted-foreground">
              <SelectValue placeholder="从数据视图选择已有数据路径…" />
            </SelectTrigger>
            <SelectContent>
              <SelectItem
                v-for="sug in dataRefSuggestions"
                :key="sug.ref"
                :value="sug.ref"
                class="font-mono text-[11px]"
              >
                {{ sug.ref }}{{ sug.preview ? ` (${sug.preview})` : "" }}
              </SelectItem>
            </SelectContent>
          </Select>
        </div>
      </div>

      <div v-if="item.bindMatch !== 'none'" class="space-y-1">
        <label
          :for="`xfa-pattern-${item.original.nodePath}`"
          class="block text-[11px] font-medium text-foreground"
        >
          数据格式掩码 (Data Pattern)
        </label>
        <input
          :id="`xfa-pattern-${item.original.nodePath}`"
          type="text"
          :value="item.dataPattern"
          placeholder="可选，如 date{YYYY-MM-DD} 或 num{z,zz9.99}"
          class="h-8 w-full rounded-sm border border-input bg-background px-2.5 font-mono text-[12px] text-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring disabled:opacity-60"
          @input="commitEdit({ dataPattern: ($event.target as HTMLInputElement).value })"
        />
      </div>

      <div v-if="item.original.editableValue" class="space-y-1">
        <label
          :for="`xfa-default-${item.original.nodePath}`"
          class="block text-[11px] font-medium text-foreground"
        >
          模板默认值 (Default Value)
        </label>
        <input
          :id="`xfa-default-${item.original.nodePath}`"
          type="text"
          :value="item.defaultValue"
          placeholder="为空表示不设默认值"
          class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] text-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring disabled:opacity-60"
          @input="commitEdit({ defaultValue: ($event.target as HTMLInputElement).value })"
        />
      </div>
    </fieldset>
  </div>
</template>
