<script setup lang="ts">
import { computed } from "vue";
import { type Field, type FieldValue, type FieldView, problemText } from "./api";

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
  FORBIDDEN: "你只有查看权限。",
  WRITE_DISABLED: "文档写入已关闭。",
  DOCUMENT_LOCKED: "有未关闭的签章请求，暂不能编辑。",
  NO_SUPPORTED_FIELDS: "这个表单没有可编辑字段。",
};

const canSave = computed(() => props.view.editable && props.draft.size > 0 && !props.busy);

function stringValue(field: Field) {
  const value = props.draft.get(field.fullName) ?? field.value;
  return typeof value === "string" ? value : "";
}
</script>

<template>
  <form class="fields" @submit.prevent="emit('save')">
    <div class="field-actions">
      <span v-if="draft.size" role="status">{{ draft.size }} 项未保存</span>
      <button v-if="view.editable" type="submit" class="primary" :disabled="!canSave">
        保存为新版本
      </button>
    </div>
    <p v-if="view.reason" class="field-notice">
      {{ reasons[view.reason] ?? problemText(view.reason) }}
    </p>
    <p v-if="view.warnings.includes('UNSUPPORTED_FIELDS')" class="field-notice">
      部分字段类型只支持查看。
    </p>
    <fieldset :disabled="busy">
      <template v-for="(field, index) in view.fields" :key="field.fullName">
        <section
          :id="`pdf-field-${index}`"
          class="field"
          :class="{ active: field.fullName === active }"
          tabindex="-1"
        >
          <div class="field-heading">
            <label :for="`pdf-input-${index}`">{{ field.fullName }}</label>
            <span v-if="field.readOnly" class="field-mode">只读</span>
          </div>
          <p
            v-if="errors.has(field.fullName)"
            class="field-error"
            :id="`pdf-error-${index}`"
            role="status"
          >
            {{ problemText(errors.get(field.fullName) ?? "") }}
          </p>
          <output v-if="field.readOnly" :id="`pdf-input-${index}`">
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
            @input="emit('change', field.fullName, ($event.target as HTMLInputElement).value)"
          />
          <label v-else-if="field.kind === 'CHECKBOX'" class="field-option">
            <input
              :id="`pdf-input-${index}`"
              type="checkbox"
              :checked="(draft.get(field.fullName) ?? field.value) === true"
              @change="emit('change', field.fullName, ($event.target as HTMLInputElement).checked)"
            />
            勾选
          </label>
          <div v-else-if="field.kind === 'RADIO'" role="radiogroup" :aria-label="field.fullName">
            <label
              v-for="(option, optionIndex) in field.options"
              :key="option.value"
              class="field-option"
            >
              <input
                :id="optionIndex === 0 ? `pdf-input-${index}` : undefined"
                :name="`radio-${index}`"
                type="radio"
                :checked="(draft.get(field.fullName) ?? field.value) === option.value"
                @change="emit('change', field.fullName, option.value)"
              />
              {{ option.label }}
            </label>
          </div>
          <select
            v-else-if="field.kind === 'SELECT'"
            :id="`pdf-input-${index}`"
            :value="stringValue(field)"
            @change="emit('change', field.fullName, ($event.target as HTMLSelectElement).value)"
          >
            <option v-if="!draft.has(field.fullName) && field.value === null" value="" disabled>
              请选择
            </option>
            <option v-for="option in field.options" :key="option.value" :value="option.value">
              {{ option.label }}
            </option>
          </select>
          <div v-if="field.widgets.length" class="field-pages">
            <button
              v-for="page in [...new Set(field.widgets.map((widget) => widget.pageIndex + 1))]"
              :key="page"
              type="button"
              @click="emit('locate', field.fullName, page)"
            >
              第 {{ page }} 页
            </button>
          </div>
        </section>
      </template>
    </fieldset>
  </form>
</template>

<style scoped>
.fields {
  min-width: 0;
}
.field-actions {
  display: flex;
  justify-content: space-between;
  gap: 0.5rem;
  align-items: center;
}
.field-actions:not(:empty) {
  margin-bottom: 0.65rem;
}
.fields fieldset {
  border: 0;
  margin: 0;
  padding: 0;
  min-width: 0;
}
.field {
  border-top: 1px solid var(--border);
  padding: 0.7rem 0.5rem;
  overflow-wrap: anywhere;
  content-visibility: auto;
  contain-intrinsic-size: auto 106px;
}
.field.active {
  background: var(--surface-subtle);
}
.field-heading {
  display: flex;
  gap: 0.5rem;
  font-size: 0.875rem;
  font-weight: 600;
}
.field-mode {
  color: var(--text-secondary);
  font-weight: normal;
  white-space: nowrap;
}
.field input[type="text"],
.field textarea,
.field select {
  display: block;
  width: 100%;
  margin-top: 0.3rem;
}
.field textarea {
  resize: vertical;
}
.field-option {
  display: flex;
  align-items: center;
  gap: 0.35rem;
  margin: 0.3rem 0;
}
.field-pages {
  display: flex;
  flex-wrap: wrap;
  gap: 0.3rem;
  margin-top: 0.35rem;
}
.field-pages button {
  font-size: 0.8rem;
  padding: 0.15rem 0.4rem;
}
.field-notice {
  color: var(--text-secondary);
}
.field-error {
  color: var(--danger);
  margin: 0.25rem 0;
}
</style>
