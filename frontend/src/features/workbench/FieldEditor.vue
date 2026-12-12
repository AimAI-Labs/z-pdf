<script setup lang="ts">
import {
  AlertTriangle,
  ClipboardPaste,
  Eraser,
  FlaskConical,
  LayoutList,
  MapPin,
  RotateCcw,
  Save,
  Search,
  Table2,
  X,
} from "@lucide/vue";
import { computed, nextTick, ref, useTemplateRef } from "vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import { type Field, type FieldValue, type InspectResult, problemText } from "./api";
import CopyCodePopover from "./components/CopyCodePopover.vue";
import { formatFieldValueForDisplay, parseBulkFieldPaste } from "./fieldBulkTools";
import { buildAcroFormSnippets } from "./fields/codeGenTools";
import FieldStressTestDialog from "./fields/FieldStressTestDialog.vue";
import { estimateFieldOverflows } from "./fields/fieldStressTools";

const EMPTY_OPTION = "__zpdf_empty__";

const props = defineProps<{
  view: Pick<InspectResult, "editable" | "reason" | "fields" | "warnings">;
  filename?: string;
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
const viewMode = ref<"cards" | "table">("cards");
const filterQuery = ref("");
const filterMode = ref<"all" | "dirty" | "editable">("all");
const pasteDialogOpen = ref(false);
const pasteText = ref("");
const stressDialogOpen = ref(false);

const overflowMap = computed(() => estimateFieldOverflows(props.view.fields, props.draft));
const codeSnippets = computed(() =>
  buildAcroFormSnippets(props.view.fields, props.draft, props.filename),
);

async function handleStressApply(
  entries: Array<{ fullName: string; value: FieldValue }>,
  commitAndPreview: boolean,
) {
  const limited = commitAndPreview && entries.length > 100 ? entries.slice(0, 100) : entries;
  for (const entry of limited) {
    emit("change", entry.fullName, entry.value);
  }
  stressDialogOpen.value = false;
  if (commitAndPreview) {
    if (entries.length > 100) {
      toast.info("单次回填上限 100 项，已截取前 100 个字段发起回填预览。");
    }
    await nextTick();
    emit("save");
  } else {
    toast.success(`已注入 ${limited.length} 个压测字段到草稿。`);
  }
}

const canSave = computed(
  () => !props.readOnly && props.view.editable && props.draft.size > 0 && !props.busy,
);

const indexedFields = computed(() => props.view.fields.map((field, index) => ({ field, index })));

const filteredFields = computed(() => {
  const q = filterQuery.value.trim().toLowerCase();
  return indexedFields.value.filter(({ field }) => {
    if (filterMode.value === "dirty" && !props.draft.has(field.fullName)) return false;
    if (filterMode.value === "editable" && (props.readOnly || field.readOnly)) return false;
    if (!q) return true;
    const current = String(props.draft.get(field.fullName) ?? field.value ?? "").toLowerCase();
    return (
      field.fullName.toLowerCase().includes(q) ||
      field.kind.toLowerCase().includes(q) ||
      current.includes(q)
    );
  });
});

function clearAllEditableValues() {
  if (props.readOnly || !props.view.editable) return;
  let cleared = 0;
  for (const field of props.view.fields) {
    if (field.readOnly) continue;
    if (field.kind === "TEXT") {
      emit("change", field.fullName, "");
      cleared += 1;
    } else if (field.kind === "CHECKBOX") {
      emit("change", field.fullName, false);
      cleared += 1;
    }
  }
  toast.info(`已清空 ${cleared} 个可写文本/复选字段到草稿。`);
}

function resetDraftValues() {
  for (const field of props.view.fields) {
    if (props.draft.has(field.fullName)) {
      emit("change", field.fullName, field.value ?? (field.kind === "CHECKBOX" ? false : ""));
    }
  }
}

async function openPasteModal() {
  pasteText.value = "";
  if (typeof navigator !== "undefined" && navigator.clipboard?.readText) {
    try {
      const clip = await navigator.clipboard.readText();
      if (clip.trim()) pasteText.value = clip;
    } catch {
      // Clipboard permission denied; user can paste manually into textarea
    }
  }
  pasteDialogOpen.value = true;
}

function applyPasteText() {
  const result = parseBulkFieldPaste(pasteText.value, props.view.fields);
  if (result.entries.length === 0) {
    toast.error("未识别到可写入的可编辑字段，请检查 JSON 或两列 TSV 格式。");
    return;
  }
  for (const entry of result.entries) {
    emit("change", entry.fullName, entry.value);
  }
  pasteDialogOpen.value = false;
  const unmatchedPart =
    result.unmatched.length > 0 ? `，${result.unmatched.length} 项未匹配或只读已跳过` : "";
  toast.success(`已将 ${result.entries.length} 个字段写入草稿${unmatchedPart}。`);
}

function uniqueWidgetPages(field: Field): number[] {
  return [...new Set(field.widgets.map((widget) => widget.pageIndex + 1))];
}

function focusField(index: number): void {
  const card = formRef.value?.querySelector<HTMLElement>(`#pdf-field-${index}`);
  const input = formRef.value?.querySelector<HTMLElement>(`#pdf-input-${index}`);
  card?.scrollIntoView({
    block: "nearest",
    behavior: window.matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth",
  });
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
      v-if="view.fields.length > 0"
      class="flex flex-wrap items-center justify-between gap-2 pb-1"
    >
      <div class="flex flex-wrap items-center gap-1.5">
        <div
          class="inline-flex rounded-[9px] bg-muted p-[2px]"
          role="group"
          aria-label="字段视图切换"
        >
          <button
            type="button"
            class="inline-flex items-center gap-1 rounded-[7px] px-2.5 py-1 text-[11px] tracking-[-0.01em] transition-[color,background-color,transform] duration-150 ease-out active:scale-[0.96] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              viewMode === 'cards'
                ? 'border border-foreground/[0.06] bg-card font-semibold text-foreground'
                : 'text-muted-foreground hover:text-foreground'
            "
            @click="viewMode = 'cards'"
          >
            <LayoutList class="size-3" />
            卡片
          </button>
          <button
            type="button"
            class="inline-flex items-center gap-1 rounded-[7px] px-2.5 py-1 text-[11px] tracking-[-0.01em] transition-[color,background-color,transform] duration-150 ease-out active:scale-[0.96] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              viewMode === 'table'
                ? 'border border-foreground/[0.06] bg-card font-semibold text-foreground'
                : 'text-muted-foreground hover:text-foreground'
            "
            @click="viewMode = 'table'"
          >
            <Table2 class="size-3" />
            表格
          </button>
        </div>

        <Transition name="fade-soft">
          <span
            v-if="!readOnly && draft.size"
            class="inline-flex items-center rounded-full border border-amber-600/25 bg-amber-50/90 px-2 py-0.5 text-[11px] font-normal text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-200"
            role="status"
          >
            {{ draft.size }} 项未应用
          </span>
        </Transition>
      </div>

      <div class="flex flex-wrap items-center gap-1.5">
        <CopyCodePopover v-if="view.fields.length > 0" :items="codeSnippets" label="导出代码" />
        <template v-if="!readOnly && view.editable">
          <Button
            type="button"
            variant="outline"
            size="xs"
            :disabled="busy"
            @click="openPasteModal"
          >
            <ClipboardPaste class="size-3" />
            批量粘贴
          </Button>
          <Button
            type="button"
            variant="outline"
            size="xs"
            :disabled="busy"
            title="使用 JSON 边界数据压测回填并检测字段宽度溢出"
            @click="stressDialogOpen = true"
          >
            <FlaskConical class="size-3" />
            JSON 压测
          </Button>
          <Button
            v-if="draft.size > 0"
            type="button"
            variant="ghost"
            size="xs"
            :disabled="busy"
            title="撤销当前未应用的草稿改动"
            @click="resetDraftValues"
          >
            <RotateCcw class="size-3" />
            重置
          </Button>
          <Button type="submit" variant="default" size="xs" :disabled="!canSave">
            <Save class="size-3" />
            应用修改
          </Button>
        </template>
      </div>
    </div>

    <div
      v-if="view.fields.length > 0 && viewMode === 'table'"
      class="flex flex-wrap items-center gap-1.5"
    >
      <label class="relative min-w-[140px] flex-1">
        <Search
          class="pointer-events-none absolute left-2.5 top-1/2 size-3.5 -translate-y-1/2 text-muted-foreground"
        />
        <input
          v-model="filterQuery"
          type="search"
          placeholder="筛选字段名、类型或值…"
          class="h-8 w-full rounded-full border border-foreground/[0.1] bg-background pl-8 pr-3 text-[12px] text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-none"
        />
      </label>
      <div class="inline-flex rounded-[9px] bg-muted p-[2px] text-[11px]">
        <button
          type="button"
          class="rounded-[7px] px-2 py-0.5 tabular-nums transition-[color,background-color,transform] duration-150 ease-out active:scale-[0.96] motion-reduce:active:scale-100"
          :class="
            filterMode === 'all'
              ? 'border border-foreground/[0.06] bg-card font-semibold text-foreground'
              : 'text-muted-foreground hover:text-foreground'
          "
          @click="filterMode = 'all'"
        >
          全部({{ view.fields.length }})
        </button>
        <button
          type="button"
          class="rounded-[7px] px-2 py-0.5 transition-[color,background-color,transform] duration-150 ease-out active:scale-[0.96] motion-reduce:active:scale-100"
          :class="
            filterMode === 'editable'
              ? 'border border-foreground/[0.06] bg-card font-semibold text-foreground'
              : 'text-muted-foreground hover:text-foreground'
          "
          @click="filterMode = 'editable'"
        >
          可写
        </button>
        <button
          type="button"
          class="rounded-[7px] px-2 py-0.5 tabular-nums transition-[color,background-color,transform] duration-150 ease-out active:scale-[0.96] motion-reduce:active:scale-100"
          :class="
            filterMode === 'dirty'
              ? 'border border-foreground/[0.06] bg-card font-semibold text-foreground'
              : 'text-muted-foreground hover:text-foreground'
          "
          @click="filterMode = 'dirty'"
        >
          已改({{ draft.size }})
        </button>
      </div>
      <Button
        v-if="!readOnly && view.editable"
        type="button"
        variant="ghost"
        size="xs"
        :disabled="busy"
        title="将所有可写文本/复选字段清空到草稿"
        @click="clearAllEditableValues"
      >
        <Eraser class="size-3" />
        清空字段
      </Button>
    </div>

    <InfoNotice v-if="readOnly && view.editable" tone="neutral">修订层预览为只读。</InfoNotice>
    <InfoNotice v-else-if="view.reason" tone="neutral">
      {{ reasons[view.reason] ?? problemText(view.reason) }}
    </InfoNotice>
    <InfoNotice v-if="view.warnings.includes('UNSUPPORTED_FIELDS')" tone="warn">
      部分字段类型只支持查看。
    </InfoNotice>

    <fieldset v-if="viewMode === 'cards'" :disabled="busy" class="m-0 min-w-0 border-0 p-0">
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
            <label :for="`pdf-input-${index}`" class="min-w-0 wrap-anywhere">{{
              field.fullName
            }}</label>
            <div class="flex shrink-0 items-center gap-1">
              <span
                v-if="overflowMap.has(field.fullName)"
                class="inline-flex items-center gap-0.5 rounded-full border border-amber-600/35 bg-amber-500/12 px-1.5 py-0.5 text-[10px] font-medium text-amber-800 dark:text-amber-200"
                :title="`预计文本宽度 ${overflowMap.get(field.fullName)?.estimatedUnits} / 控件容量 ${overflowMap.get(field.fullName)?.capacityUnits}`"
              >
                <AlertTriangle class="size-2.5" />
                {{
                  overflowMap.get(field.fullName)?.exceedsMaxLength ? "超出最大长度" : "预计溢出"
                }}
              </span>
              <span
                v-if="readOnly || field.readOnly"
                class="shrink-0 rounded-full border border-foreground/[0.08] bg-background px-2 py-0.5 text-[11px] font-normal text-muted-foreground"
              >
                只读
              </span>
            </div>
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

    <fieldset
      v-else
      :disabled="busy"
      class="m-0 min-w-0 overflow-x-auto rounded-[11px] border border-foreground/[0.08] bg-background/70 p-0"
    >
      <table class="w-full border-collapse text-left text-[12px]">
        <thead class="bg-muted/60 text-[11px] text-muted-foreground">
          <tr class="border-b border-foreground/[0.07]">
            <th class="px-2.5 py-2 font-semibold">字段</th>
            <th class="px-2.5 py-2 font-semibold">值 / 编辑</th>
            <th class="w-14 px-2.5 py-2 text-right font-semibold">定位</th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="{ field, index } in filteredFields"
            :key="field.fullName"
            :id="`pdf-field-${index}`"
            class="border-b border-foreground/[0.06] transition-colors last:border-b-0"
            :class="[
              field.fullName === active ? 'bg-primary/[0.06]' : 'hover:bg-card/80',
              draft.has(field.fullName) ? 'bg-amber-500/[0.05]' : '',
            ]"
          >
            <td class="max-w-[140px] px-2.5 py-2 align-top">
              <div
                class="truncate font-mono text-[11px] font-semibold text-foreground"
                :title="field.fullName"
              >
                {{ field.fullName }}
              </div>
              <div
                class="mt-0.5 flex flex-wrap items-center gap-1 text-[10px] text-muted-foreground"
              >
                <span>{{ field.kind }}</span>
                <span v-if="field.maxLength">· ≤{{ field.maxLength }}</span>
                <span v-if="readOnly || field.readOnly" class="text-amber-700 dark:text-amber-300"
                  >· 只读</span
                >
                <span
                  v-if="overflowMap.has(field.fullName)"
                  class="text-amber-700 dark:text-amber-300"
                  :title="`预计宽度 ${overflowMap.get(field.fullName)?.estimatedUnits} / 容量 ${overflowMap.get(field.fullName)?.capacityUnits}`"
                >
                  · 溢出({{ overflowMap.get(field.fullName)?.ratio }}×)
                </span>
              </div>
              <p v-if="errors.has(field.fullName)" class="mt-0.5 text-[10px] text-destructive">
                {{ problemText(errors.get(field.fullName) ?? "") }}
              </p>
            </td>
            <td class="px-2.5 py-2 align-top">
              <span
                v-if="readOnly || field.readOnly"
                class="block break-words text-[11px] text-muted-foreground"
              >
                {{ formatFieldValueForDisplay(field, field.value) }}
              </span>
              <input
                v-else-if="field.kind === 'TEXT'"
                :id="`pdf-input-${index}`"
                type="text"
                :value="stringValue(field)"
                :maxlength="field.maxLength ?? undefined"
                class="h-7.5 w-full min-w-[110px] rounded-sm border border-input bg-card px-2 text-[12px] text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-none"
                @input="emit('change', field.fullName, ($event.target as HTMLInputElement).value)"
              />
              <label
                v-else-if="field.kind === 'CHECKBOX'"
                class="inline-flex cursor-pointer items-center gap-1.5 text-[11px]"
              >
                <input
                  :id="`pdf-input-${index}`"
                  type="checkbox"
                  :checked="(draft.get(field.fullName) ?? field.value) === true"
                  class="size-3.5 accent-primary"
                  @change="
                    emit('change', field.fullName, ($event.target as HTMLInputElement).checked)
                  "
                />
                {{ (draft.get(field.fullName) ?? field.value) === true ? "已勾选" : "未勾选" }}
              </label>
              <select
                v-else-if="field.kind === 'SELECT' || field.kind === 'RADIO'"
                :id="`pdf-input-${index}`"
                :value="stringValue(field)"
                class="h-7.5 w-full min-w-[110px] rounded-sm border border-input bg-card px-1.5 text-[12px] text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-none"
                @change="emit('change', field.fullName, ($event.target as HTMLSelectElement).value)"
              >
                <option value="">请选择</option>
                <option v-for="opt in field.options" :key="opt.value" :value="opt.value">
                  {{ opt.label }}
                </option>
              </select>
              <span v-else class="text-[11px] text-muted-foreground">—</span>
            </td>
            <td class="px-2.5 py-2 text-right align-top">
              <button
                v-if="field.widgets.length"
                type="button"
                class="inline-flex items-center gap-0.5 rounded-[6px] px-1.5 py-0.5 text-[11px] tabular-nums text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted hover:text-foreground active:scale-[0.95] motion-reduce:active:scale-100"
                :title="`跳到第 ${uniqueWidgetPages(field)[0]} 页`"
                @click="emit('locate', field.fullName, uniqueWidgetPages(field)[0] ?? 1)"
              >
                <MapPin class="size-3" />
                {{ uniqueWidgetPages(field)[0] }}
              </button>
            </td>
          </tr>
          <tr v-if="filteredFields.length === 0">
            <td colspan="3" class="px-3 py-5 text-center text-[12px] text-muted-foreground">
              无匹配字段
            </td>
          </tr>
        </tbody>
      </table>
    </fieldset>

    <Dialog v-model:open="pasteDialogOpen">
      <DialogContent
        class="flex max-h-[85dvh] max-w-[min(32rem,calc(100%-2rem))] flex-col overflow-hidden p-0"
      >
        <div
          class="flex shrink-0 items-start justify-between gap-3 border-b border-foreground/[0.06] px-6 py-4"
        >
          <div class="flex min-w-0 items-center gap-3">
            <div
              class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-primary/10 text-primary"
            >
              <ClipboardPaste class="size-4.5" aria-hidden="true" />
            </div>
            <div class="min-w-0">
              <DialogTitle class="text-[16px] font-semibold tracking-[-0.015em] text-foreground">
                批量粘贴字段数据
              </DialogTitle>
              <DialogDescription class="mt-0.5 text-[12px] leading-relaxed text-muted-foreground">
                支持 JSON 对象、Excel 两列（TSV）或 key=value 行，自动匹配可写字段。
              </DialogDescription>
            </div>
          </div>
          <DialogClose as-child>
            <button
              type="button"
              class="flex size-7 shrink-0 items-center justify-center rounded-md text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-accent hover:text-foreground active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
              aria-label="关闭弹窗"
            >
              <X class="size-4" aria-hidden="true" />
            </button>
          </DialogClose>
        </div>

        <div class="min-h-0 flex-1 overflow-y-auto overscroll-contain px-6 py-4">
          <textarea
            v-model="pasteText"
            rows="9"
            placeholder='示例：&#10;{"applicantName": "张三", "agreed": true}&#10;或 Excel 复制的两列：&#10;applicantName	张三'
            class="w-full rounded-[11px] border border-input bg-background/60 p-3 font-mono text-[12px] leading-relaxed text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-none"
          />
        </div>

        <div
          class="flex shrink-0 items-center justify-end gap-2.5 border-t border-foreground/[0.06] bg-background/50 px-6 py-3.5"
        >
          <Button type="button" variant="outline" size="sm" @click="pasteDialogOpen = false">
            取消
          </Button>
          <Button type="button" variant="default" size="sm" @click="applyPasteText">
            解析并写入草稿
          </Button>
        </div>
      </DialogContent>
    </Dialog>

    <FieldStressTestDialog
      v-model:open="stressDialogOpen"
      :fields="view.fields"
      :draft="draft"
      :busy="busy"
      @apply="handleStressApply"
    />
  </form>
</template>

<style scoped>
.field-item {
  overflow-wrap: anywhere;
  content-visibility: auto;
  contain-intrinsic-size: auto 106px;
}
</style>
