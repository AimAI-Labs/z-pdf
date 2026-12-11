<script setup lang="ts">
import { AlertTriangle, LoaderCircle, Wand2, X } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import type { InspectResult, PdfTransformOptions } from "../types";

const props = defineProps<{
  open: boolean;
  inspected?: InspectResult;
  busy: boolean;
}>();

const emit = defineEmits<{
  "update:open": [open: boolean];
  submit: [options: PdfTransformOptions];
}>();

const flattenForm = ref(false);
const flattenScope = ref<"all" | "selected">("all");
const selectedFieldNames = ref<string[]>([]);
const stripInfo = ref(false);
const stripXmp = ref(false);
const stripJavaScriptAndActions = ref(true);
const stripAnnotations = ref(false);
const flattenRevisions = ref(true);
const confirmSignatureInvalidation = ref(false);

const isXfa = computed(
  () => props.inspected?.format === "XFA" || props.inspected?.format === "HYBRID_XFA",
);
const isAcroForm = computed(() => props.inspected?.format === "ACROFORM");
const flattenableFields = computed(() =>
  (props.inspected?.fields ?? []).filter((f) => f.kind !== "SIGNATURE"),
);
const hasSignature = computed(() => props.inspected?.hasSignature === true);

watch(
  () => props.open,
  (isOpen) => {
    if (!isOpen) return;
    flattenForm.value = isAcroForm.value && flattenableFields.value.length > 0;
    flattenScope.value = "all";
    selectedFieldNames.value = [];
    stripInfo.value = false;
    stripXmp.value = false;
    stripJavaScriptAndActions.value = true;
    stripAnnotations.value = false;
    flattenRevisions.value = true;
    confirmSignatureInvalidation.value = false;
  },
);

const hasAnyAction = computed(
  () =>
    flattenForm.value ||
    stripInfo.value ||
    stripXmp.value ||
    stripJavaScriptAndActions.value ||
    stripAnnotations.value ||
    flattenRevisions.value,
);

const canSubmit = computed(() => {
  if (props.busy || !hasAnyAction.value) return false;
  if (
    flattenForm.value &&
    flattenScope.value === "selected" &&
    selectedFieldNames.value.length === 0
  ) {
    return false;
  }
  if (hasSignature.value && !confirmSignatureInvalidation.value) return false;
  return true;
});

function toggleFieldName(name: string) {
  if (selectedFieldNames.value.includes(name)) {
    selectedFieldNames.value = selectedFieldNames.value.filter((item) => item !== name);
  } else {
    selectedFieldNames.value = [...selectedFieldNames.value, name];
  }
}

function handleSubmit() {
  if (!canSubmit.value) return;
  emit("submit", {
    flattenForm: flattenForm.value && !isXfa.value,
    flattenFieldNames:
      flattenForm.value && flattenScope.value === "selected" ? selectedFieldNames.value : undefined,
    stripInfo: stripInfo.value,
    stripXmp: stripXmp.value,
    stripJavaScriptAndActions: stripJavaScriptAndActions.value,
    stripAnnotations: stripAnnotations.value,
    flattenRevisions: flattenRevisions.value,
    allowInvalidateSignature: hasSignature.value && confirmSignatureInvalidation.value,
  });
}
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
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
            <Wand2 class="size-4.5" aria-hidden="true" />
          </div>
          <div class="min-w-0">
            <DialogTitle class="text-[16px] font-semibold tracking-[-0.015em] text-foreground">
              AcroForm 展平与文档清洗净化
            </DialogTitle>
            <DialogDescription class="mt-0.5 text-[12px] leading-relaxed text-muted-foreground">
              在请求级临时区无状态重写 PDF，输出干净单层文档。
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

      <div
        class="min-h-0 flex-1 space-y-4 overflow-y-auto overscroll-contain px-6 py-4 text-[13px] [scrollbar-gutter:stable]"
      >
        <InfoNotice
          v-if="isXfa"
          tone="warn"
          title="动态/混合 XFA 表单不支持 AcroForm 展平"
          description="仍可执行元数据、脚本及修订层的清洗净化，但不可勾选 AcroForm 展平。"
        />

        <section class="space-y-2">
          <h3 class="text-[11px] font-semibold uppercase tracking-[0.05em] text-muted-foreground">
            表单展平 (Flatten)
          </h3>
          <div
            class="grid gap-2.5 rounded-[11px] border border-foreground/[0.08] bg-background/70 p-3.5"
          >
            <label
              class="flex cursor-pointer items-start gap-2.5"
              :class="{
                'cursor-not-allowed opacity-50': !isAcroForm || flattenableFields.length === 0,
              }"
            >
              <input
                v-model="flattenForm"
                type="checkbox"
                :disabled="!isAcroForm || flattenableFields.length === 0"
                class="mt-0.5 size-3.5 shrink-0 accent-primary"
              />
              <span>
                <span class="block font-semibold text-foreground"> 展平 AcroForm 表单字段 </span>
                <span class="mt-0.5 block text-[11px] leading-relaxed text-muted-foreground">
                  保留字段外观，移除可编辑表单域防止篡改（共
                  {{ flattenableFields.length }} 个可展平字段）
                </span>
              </span>
            </label>

            <div
              v-if="flattenForm && isAcroForm && flattenableFields.length > 0"
              class="ml-6 grid gap-2 border-l-2 border-primary/25 pl-3"
            >
              <div class="flex items-center gap-4 text-[12px]">
                <label class="inline-flex cursor-pointer items-center gap-1.5">
                  <input v-model="flattenScope" type="radio" value="all" class="accent-primary" />
                  全部字段
                </label>
                <label class="inline-flex cursor-pointer items-center gap-1.5">
                  <input
                    v-model="flattenScope"
                    type="radio"
                    value="selected"
                    class="accent-primary"
                  />
                  仅展平指定字段
                </label>
              </div>
              <div
                v-if="flattenScope === 'selected'"
                class="grid max-h-32 gap-1 overflow-y-auto rounded-sm border border-foreground/[0.08] bg-card p-2.5"
              >
                <label
                  v-for="field in flattenableFields"
                  :key="field.fullName"
                  class="flex cursor-pointer items-center gap-2 text-[11px]"
                >
                  <input
                    type="checkbox"
                    :checked="selectedFieldNames.includes(field.fullName)"
                    class="size-3.5 accent-primary"
                    @change="toggleFieldName(field.fullName)"
                  />
                  <span class="truncate font-mono">{{ field.fullName }}</span>
                </label>
              </div>
            </div>
          </div>
        </section>

        <section class="space-y-2">
          <h3 class="text-[11px] font-semibold uppercase tracking-[0.05em] text-muted-foreground">
            清洗净化 (Sanitize)
          </h3>
          <div
            class="grid gap-2.5 rounded-[11px] border border-foreground/[0.08] bg-background/70 p-3.5 text-[12px]"
          >
            <label class="flex cursor-pointer items-center gap-2.5">
              <input
                v-model="stripJavaScriptAndActions"
                type="checkbox"
                class="size-3.5 shrink-0 accent-primary"
              />
              <span>剥离 JavaScript、/OpenAction、/AA 与危险触发动作</span>
            </label>
            <label class="flex cursor-pointer items-center gap-2.5">
              <input v-model="stripInfo" type="checkbox" class="size-3.5 shrink-0 accent-primary" />
              <span>清除 Info 元信息（Title / Author / Producer / Creator 等）</span>
            </label>
            <label class="flex cursor-pointer items-center gap-2.5">
              <input v-model="stripXmp" type="checkbox" class="size-3.5 shrink-0 accent-primary" />
              <span>清除 Catalog XMP 元数据流（/Metadata）</span>
            </label>
            <label class="flex cursor-pointer items-center gap-2.5">
              <input
                v-model="stripAnnotations"
                type="checkbox"
                class="size-3.5 shrink-0 accent-primary"
              />
              <span>移除非控件批注（批注、链接框、手绘标注）</span>
            </label>
            <label class="flex cursor-pointer items-center gap-2.5">
              <input
                v-model="flattenRevisions"
                type="checkbox"
                class="size-3.5 shrink-0 accent-primary"
              />
              <span>非增量重写并压扁历史修订增量层（输出单层干净 PDF）</span>
            </label>
          </div>
        </section>

        <div
          v-if="hasSignature"
          class="grid gap-2 rounded-[11px] border border-destructive/30 bg-destructive/[0.06] p-3.5 text-destructive"
        >
          <div class="flex items-center gap-1.5 text-[13px] font-semibold">
            <AlertTriangle class="size-4 shrink-0" />
            当前 PDF 包含数字签名
          </div>
          <p class="text-[11px] leading-relaxed">
            展平或非增量重写清洗会破坏原有数字签名 ByteRange，系统将一并剥离旧签名字典。
          </p>
          <label class="flex cursor-pointer items-center gap-2 text-[12px] font-semibold">
            <input
              v-model="confirmSignatureInvalidation"
              type="checkbox"
              class="size-3.5 accent-destructive"
            />
            我已知晓并确认使既有数字签名失效
          </label>
        </div>
      </div>

      <div
        class="flex shrink-0 items-center justify-end gap-2.5 border-t border-foreground/[0.06] bg-background/50 px-6 py-3.5"
      >
        <Button type="button" variant="outline" size="sm" @click="emit('update:open', false)">
          取消
        </Button>
        <Button
          type="button"
          variant="default"
          size="sm"
          :disabled="!canSubmit"
          @click="handleSubmit"
        >
          <LoaderCircle v-if="busy" class="size-3.5 animate-spin" />
          <Wand2 v-else class="size-3.5" />
          {{ busy ? "正在处理…" : "执行并预览新 PDF" }}
        </Button>
      </div>
    </DialogContent>
  </Dialog>
</template>
