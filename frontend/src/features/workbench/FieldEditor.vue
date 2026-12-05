<script setup lang="ts">
import { MapPin, Save } from "@lucide/vue";
import { computed } from "vue";
import { Button } from "@/components/ui/button";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { type Field, type FieldValue, type FieldView, problemText } from "./api";

const EMPTY_OPTION = "__zpdf_empty__";

const props = defineProps<{
  view: FieldView;
  draft: Map<string, FieldValue>;
  active: string | null;
  errors: Map<string, string>;
  busy: boolean;
}>();
const emit = defineEmits<{
  change: [name: string, value: FieldValue];
  locate: [name: string, page: number];
  save: [];
}>();

const reasons: Record<string, string> = {
  HISTORICAL_VERSION: "历史版本只能查看。",
  SIGNATURE_PRESENT: "文件包含数字签名，字段为只读。",
  XFA_VIEW_ONLY: "XFA 表单为只读，部分文件可能无法预览。",
  PREVIEW_ONLY: "文件没有可编辑的 AcroForm 字段。",
  TEMPLATE_READ_ONLY: "此模板仅提供字段读取。",
  WRITE_DISABLED: "文档写入已关闭。",
  DOCUMENT_LOCKED: "有未关闭的签章请求，暂不能编辑。",
  NO_SUPPORTED_FIELDS: "这个表单没有可编辑字段。",
};

const canSave = computed(() => props.view.editable && props.draft.size > 0 && !props.busy);

function stringValue(field: Field) {
  const value = props.draft.get(field.fullName) ?? field.value;
  return typeof value === "string" ? value : "";
}

function selectModelValue(field: Field): string | undefined {
  const value = props.draft.get(field.fullName) ?? field.value;
  if (typeof value !== "string") return undefined;
  return value === "" ? EMPTY_OPTION : value;
}

function encodeOption(value: string) {
  return value === "" ? EMPTY_OPTION : value;
}

function handleSelectChange(fullName: string, raw: unknown) {
  if (raw === null || raw === undefined) return;
  const value = String(raw);
  emit("change", fullName, value === EMPTY_OPTION ? "" : value);
}
</script>

<template>
  <form class="min-w-0 space-y-2.5" @submit.prevent="emit('save')">
    <div
      v-if="draft.size || view.editable"
      class="flex flex-wrap items-center justify-between gap-2 pb-1"
    >
      <Transition name="fade-soft">
        <span
          v-if="draft.size"
          class="inline-flex items-center rounded-md bg-amber-50 px-2 py-0.5 text-xs font-medium text-amber-800 ring-1 ring-amber-200/80"
          role="status"
        >
          {{ draft.size }} 项未保存
        </span>
      </Transition>
      <Button
        v-if="view.editable"
        type="submit"
        variant="default"
        size="sm"
        class="ml-auto"
        :disabled="!canSave"
      >
        <Save class="size-3.5" />
        保存为新版本
      </Button>
    </div>

    <p
      v-if="view.reason"
      class="rounded-md border border-border bg-muted/50 px-3 py-2 text-xs text-muted-foreground"
    >
      {{ reasons[view.reason] ?? problemText(view.reason) }}
    </p>
    <p
      v-if="view.warnings.includes('UNSUPPORTED_FIELDS')"
      class="rounded-md border border-amber-200 bg-amber-50/70 px-3 py-2 text-xs text-amber-900"
    >
      部分字段类型只支持查看。
    </p>

    <fieldset :disabled="busy" class="m-0 min-w-0 border-0 p-0">
      <template v-for="(field, index) in view.fields" :key="field.fullName">
        <section
          :id="`pdf-field-${index}`"
          class="field-item border-t border-border/80 px-2.5 py-3 transition-colors duration-150 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring/60"
          :class="
            field.fullName === active
              ? 'bg-accent/70 ring-1 ring-inset ring-primary/20 rounded-md'
              : 'hover:bg-muted/35'
          "
          tabindex="-1"
        >
          <div
            class="flex items-center justify-between gap-2 text-xs font-semibold text-foreground"
          >
            <label :for="`pdf-input-${index}`" class="break-words">{{ field.fullName }}</label>
            <span
              v-if="field.readOnly"
              class="shrink-0 rounded bg-muted px-1.5 py-0.5 text-[11px] font-normal text-muted-foreground"
            >
              只读
            </span>
          </div>

          <Transition name="fade-soft">
            <p
              v-if="errors.has(field.fullName)"
              :id="`pdf-error-${index}`"
              class="mt-1.5 text-xs text-destructive"
              role="status"
            >
              {{ problemText(errors.get(field.fullName) ?? "") }}
            </p>
          </Transition>

          <output
            v-if="field.readOnly"
            :id="`pdf-input-${index}`"
            class="mt-1.5 block rounded-md bg-muted/40 px-2.5 py-1.5 text-sm text-foreground break-words"
          >
            {{
              typeof field.value === "boolean"
                ? field.value
                  ? "已勾选"
                  : "未勾选"
                : (field.options.find((option) => option.value === field.value)?.label ??
                  field.value ??
                  "—")
            }}
          </output>

          <textarea
            v-else-if="field.kind === 'TEXT' && field.multiline"
            :id="`pdf-input-${index}`"
            :value="stringValue(field)"
            :required="field.required && draft.has(field.fullName)"
            :maxlength="field.maxLength ?? undefined"
            rows="3"
            :aria-describedby="errors.has(field.fullName) ? `pdf-error-${index}` : undefined"
            class="mt-1.5 block w-full resize-y rounded-md border border-input bg-card px-2.5 py-1.5 text-sm text-foreground shadow-2xs transition-[border-color,box-shadow] duration-150 focus:outline-none focus:ring-2 focus:ring-ring/60"
            @input="emit('change', field.fullName, ($event.target as HTMLTextAreaElement).value)"
          />

          <input
            v-else-if="field.kind === 'TEXT'"
            :id="`pdf-input-${index}`"
            type="text"
            :value="stringValue(field)"
            :required="field.required && draft.has(field.fullName)"
            :maxlength="field.maxLength ?? undefined"
            :aria-describedby="errors.has(field.fullName) ? `pdf-error-${index}` : undefined"
            class="mt-1.5 block h-8.5 w-full rounded-md border border-input bg-card px-2.5 py-1.5 text-sm text-foreground shadow-2xs transition-[border-color,box-shadow] duration-150 focus:outline-none focus:ring-2 focus:ring-ring/60"
            @input="emit('change', field.fullName, ($event.target as HTMLInputElement).value)"
          />

          <label
            v-else-if="field.kind === 'CHECKBOX'"
            class="mt-1.5 inline-flex cursor-pointer items-center gap-2 text-sm text-foreground select-none"
          >
            <input
              :id="`pdf-input-${index}`"
              type="checkbox"
              :checked="(draft.get(field.fullName) ?? field.value) === true"
              class="size-4 rounded border-input accent-primary transition-colors"
              @change="emit('change', field.fullName, ($event.target as HTMLInputElement).checked)"
            />
            勾选
          </label>

          <div
            v-else-if="field.kind === 'RADIO'"
            role="radiogroup"
            :aria-label="field.fullName"
            class="mt-1.5 grid gap-1.5"
          >
            <label
              v-for="(option, optionIndex) in field.options"
              :key="option.value"
              class="inline-flex cursor-pointer items-center gap-2 text-sm text-foreground select-none"
            >
              <input
                :id="optionIndex === 0 ? `pdf-input-${index}` : undefined"
                :name="`radio-${index}`"
                type="radio"
                :checked="(draft.get(field.fullName) ?? field.value) === option.value"
                class="size-4 border-input accent-primary"
                @change="emit('change', field.fullName, option.value)"
              />
              {{ option.label }}
            </label>
          </div>

          <div v-else-if="field.kind === 'SELECT'" class="mt-1.5">
            <Select
              :model-value="selectModelValue(field)"
              :disabled="busy"
              @update:model-value="(val) => handleSelectChange(field.fullName, val)"
            >
              <SelectTrigger :id="`pdf-input-${index}`">
                <SelectValue placeholder="请选择" />
              </SelectTrigger>
              <SelectContent>
                <SelectItem
                  v-for="option in field.options"
                  :key="encodeOption(option.value)"
                  :value="encodeOption(option.value)"
                >
                  {{ option.label }}
                </SelectItem>
              </SelectContent>
            </Select>
          </div>

          <div v-if="field.widgets.length" class="mt-2 flex flex-wrap gap-1.5">
            <Button
              v-for="page in [...new Set(field.widgets.map((widget) => widget.pageIndex + 1))]"
              :key="page"
              type="button"
              variant="secondary"
              size="xs"
              @click="emit('locate', field.fullName, page)"
            >
              <MapPin class="size-3" />
              第 {{ page }} 页
            </Button>
          </div>
        </section>
      </template>
    </fieldset>
  </form>
</template>

<style scoped>
.field-item {
  overflow-wrap: anywhere;
  content-visibility: auto;
  contain-intrinsic-size: auto 106px;
}
</style>
