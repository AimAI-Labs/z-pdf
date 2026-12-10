<script setup lang="ts">
import { MapPin, Save } from "@lucide/vue";
import { computed, useTemplateRef } from "vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { type Field, type FieldValue, type InspectResult, problemText } from "./api";

const EMPTY_OPTION = "__zpdf_empty__";

const props = defineProps<{
  view: Pick<InspectResult, "editable" | "reason" | "fields" | "warnings">;
  draft: ReadonlyMap<string, FieldValue>;
  active: string | null;
  errors: ReadonlyMap<string, string>;
  busy: boolean;
  readOnly?: boolean;
}>();
const emit = defineEmits<{
  change: [name: string, value: FieldValue];
  locate: [name: string, page: number];
  save: [];
}>();

const reasons: Record<string, string> = {
  SIGNATURE_PRESENT: "文件包含数字签名，字段为只读。",
  XFA_VIEW_ONLY: "XFA 字段为只读。可预览的表单值显示在页面上。",
  PREVIEW_ONLY: "文件没有可编辑的 AcroForm 字段。",
  WRITE_DISABLED: "当前环境已关闭 PDF 写入。",
  NO_SUPPORTED_FIELDS: "这个表单没有可编辑字段。",
};

const formRef = useTemplateRef<HTMLFormElement>("formRef");
const canSave = computed(
  () => !props.readOnly && props.view.editable && props.draft.size > 0 && !props.busy,
);

function uniqueWidgetPages(field: Field): number[] {
  return [...new Set(field.widgets.map((widget) => widget.pageIndex + 1))];
}

function focusField(index: number): void {
  const card = formRef.value?.querySelector<HTMLElement>(`#pdf-field-${index}`);
  const input = formRef.value?.querySelector<HTMLElement>(`#pdf-input-${index}`);
  card?.scrollIntoView({ block: "nearest", behavior: "smooth" });
  (input ?? card)?.focus({ preventScroll: true });
}

defineExpose({ focusField });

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
  <form ref="formRef" class="min-w-0 space-y-3" @submit.prevent="emit('save')">
    <div
      v-if="!readOnly && (draft.size || view.editable)"
      class="flex flex-wrap items-center justify-between gap-2 pb-1"
    >
      <Transition name="fade-soft">
        <span
          v-if="draft.size"
          class="inline-flex items-center rounded-full border border-amber-600/25 bg-amber-50/90 px-2.5 py-0.5 text-[12px] font-normal text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-200"
          role="status"
        >
          {{ draft.size }} 项未应用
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
        应用修改
      </Button>
    </div>

    <InfoNotice v-if="readOnly && view.editable" tone="neutral">修订层预览为只读。</InfoNotice>
    <InfoNotice v-else-if="view.reason" tone="neutral">
      {{ reasons[view.reason] ?? problemText(view.reason) }}
    </InfoNotice>
    <InfoNotice v-if="view.warnings.includes('UNSUPPORTED_FIELDS')" tone="warn">
      部分字段类型只支持查看。
    </InfoNotice>

    <fieldset :disabled="busy" class="m-0 min-w-0 border-0 p-0">
      <template v-for="(field, index) in view.fields" :key="field.fullName">
        <section
          :id="`pdf-field-${index}`"
          class="field-item border-t border-foreground/[0.06] px-2.5 py-3.5 transition-colors duration-150 focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring"
          :class="
            field.fullName === active
              ? 'rounded-sm bg-primary/[0.06] ring-1 ring-inset ring-primary/25'
              : 'hover:bg-background/70'
          "
          tabindex="-1"
        >
          <div
            class="flex items-center justify-between gap-2 text-[13px] font-semibold tracking-[-0.012em] text-foreground"
          >
            <label :for="`pdf-input-${index}`" class="break-words">{{ field.fullName }}</label>
            <span
              v-if="readOnly || field.readOnly"
              class="shrink-0 rounded-full border border-foreground/[0.08] bg-background px-2 py-0.5 text-[11px] font-normal text-muted-foreground"
            >
              只读
            </span>
          </div>

          <Transition name="fade-soft">
            <p
              v-if="errors.has(field.fullName)"
              :id="`pdf-error-${index}`"
              class="mt-1.5 text-[12px] text-destructive"
              role="status"
            >
              {{ problemText(errors.get(field.fullName) ?? "") }}
            </p>
          </Transition>

          <output
            v-if="readOnly || field.readOnly"
            :id="`pdf-input-${index}`"
            class="mt-2 block rounded-sm bg-background px-2.5 py-1.5 text-[13px] text-foreground break-words"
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
            class="mt-2 block w-full resize-y rounded-sm border border-input bg-card px-2.5 py-1.5 text-[13px] text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-2 focus:outline-offset-0 focus:outline-ring"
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
            class="mt-2 block h-8.5 w-full rounded-sm border border-input bg-card px-2.5 py-1.5 text-[13px] text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-2 focus:outline-offset-0 focus:outline-ring"
            @input="emit('change', field.fullName, ($event.target as HTMLInputElement).value)"
          />

          <label
            v-else-if="field.kind === 'CHECKBOX'"
            class="mt-2 inline-flex cursor-pointer items-center gap-2 text-[13px] text-foreground select-none"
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
            class="mt-2 grid gap-1.5"
          >
            <label
              v-for="(option, optionIndex) in field.options"
              :key="option.value"
              class="inline-flex cursor-pointer items-center gap-2 text-[13px] text-foreground select-none"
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

          <div v-else-if="field.kind === 'SELECT'" class="mt-2">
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

          <div v-if="field.widgets.length" class="mt-2.5 flex flex-wrap gap-1.5">
            <Button
              v-for="page in uniqueWidgetPages(field)"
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
