<script setup lang="ts">
import { AlertTriangle, FlaskConical, Play, Sparkles, X } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import type { Field, FieldValue } from "../types";
import {
  exportFieldsJson,
  generateStressJson,
  inspectStressPayload,
  type StressPreset,
} from "./fieldStressTools";

const props = defineProps<{
  open: boolean;
  fields: readonly Field[];
  draft: ReadonlyMap<string, FieldValue>;
  busy: boolean;
}>();

const emit = defineEmits<{
  "update:open": [open: boolean];
  apply: [entries: Array<{ fullName: string; value: FieldValue }>, commitAndPreview: boolean];
}>();

const jsonText = ref("");

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen && !jsonText.value.trim()) {
      jsonText.value = exportFieldsJson(props.fields, props.draft);
    }
  },
);

function loadCurrent() {
  jsonText.value = exportFieldsJson(props.fields, props.draft);
}

function loadPreset(preset: StressPreset) {
  jsonText.value = generateStressJson(props.fields, preset);
}

const inspection = computed(() => inspectStressPayload(jsonText.value, props.fields));
const overBatchLimit = computed(() => inspection.value.entries.length > 100);
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent
      class="flex max-h-[85dvh] max-w-[min(42rem,calc(100%-2rem))] flex-col overflow-hidden p-0"
    >
      <div
        class="flex shrink-0 items-start justify-between gap-3 border-b border-foreground/[0.06] px-6 py-4"
      >
        <div class="flex min-w-0 items-center gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-primary/10 text-primary"
          >
            <FlaskConical class="size-4.5" aria-hidden="true" />
          </div>
          <div class="min-w-0">
            <DialogTitle class="text-[16px] font-semibold tracking-[-0.015em] text-foreground">
              JSON 表单回填压测与溢出检查
            </DialogTitle>
            <DialogDescription class="mt-0.5 text-[12px] leading-relaxed text-muted-foreground">
              生成超长边界值、生僻汉字与符号或空值样本，预检字段溢出并直接预览回填效果。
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
        class="min-h-0 flex-1 space-y-4 overflow-y-auto overscroll-contain px-6 py-4 [scrollbar-gutter:stable]"
      >
        <div class="flex flex-wrap items-center gap-1.5">
          <Button type="button" variant="outline" size="xs" @click="loadCurrent">
            填充当前值
          </Button>
          <Button type="button" variant="outline" size="xs" @click="loadPreset('overflow')">
            <Sparkles class="size-3" />
            超长溢出样本
          </Button>
          <Button type="button" variant="outline" size="xs" @click="loadPreset('cjkRare')">
            生僻字与符号
          </Button>
          <Button type="button" variant="outline" size="xs" @click="loadPreset('emptyRequired')">
            边界空值
          </Button>
        </div>

        <textarea
          v-model="jsonText"
          rows="10"
          spellcheck="false"
          placeholder='{"fieldName": "test value"}'
          class="w-full rounded-[11px] border border-input bg-background/60 p-3 font-mono text-[12px] leading-relaxed text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-none"
        />

        <div
          class="grid gap-1.5 rounded-[11px] border border-foreground/[0.06] bg-background/80 px-3.5 py-2.5 text-[12px]"
        >
          <p v-if="!inspection.valid" class="text-destructive">JSON 格式无效，请输入键值对象。</p>
          <template v-else>
            <div class="flex flex-wrap items-center gap-3 tabular-nums">
              <span>
                命中可写字段：<strong class="font-semibold">{{ inspection.entries.length }}</strong>
              </span>
              <span v-if="inspection.unmatched.length > 0" class="text-muted-foreground">
                跳过未匹配/只读：{{ inspection.unmatched.length }}
              </span>
              <span
                v-if="inspection.overflowFields.length > 0"
                class="inline-flex items-center gap-1 font-semibold text-amber-700 dark:text-amber-300"
              >
                <AlertTriangle class="size-3.5" />
                预计溢出字段：{{ inspection.overflowFields.length }}
              </span>
            </div>
            <p v-if="overBatchLimit" class="text-[11px] text-amber-700 dark:text-amber-300">
              提示：后端单次回填上限为 100 个字段，点击“写入并回填预览”将提交前 100 项。
            </p>
            <div
              v-if="inspection.overflowFields.length > 0"
              class="flex flex-wrap gap-1 pt-0.5 text-[11px]"
            >
              <span
                v-for="item in inspection.overflowFields.slice(0, 8)"
                :key="item.fullName"
                class="rounded-full border border-amber-600/25 bg-amber-500/10 px-2 py-0.5 font-mono text-[10px] tabular-nums text-amber-800 dark:text-amber-200"
                :title="`估算占用 ${item.info.estimatedUnits} 字宽 / 容量 ${item.info.capacityUnits} 字宽`"
              >
                {{ item.fullName }} ({{ item.info.ratio }}×)
              </span>
              <span
                v-if="inspection.overflowFields.length > 8"
                class="text-[10px] text-muted-foreground"
              >
                等共 {{ inspection.overflowFields.length }} 项
              </span>
            </div>
          </template>
        </div>
      </div>

      <div
        class="flex shrink-0 flex-wrap items-center justify-end gap-2.5 border-t border-foreground/[0.06] bg-background/50 px-6 py-3.5"
      >
        <Button type="button" variant="outline" size="sm" @click="emit('update:open', false)">
          取消
        </Button>
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="!inspection.valid || inspection.entries.length === 0 || busy"
          @click="emit('apply', inspection.entries, false)"
        >
          写入草稿
        </Button>
        <Button
          type="button"
          variant="default"
          size="sm"
          :disabled="!inspection.valid || inspection.entries.length === 0 || busy"
          @click="emit('apply', inspection.entries, true)"
        >
          <Play class="size-3.5" />
          写入并回填预览
        </Button>
      </div>
    </DialogContent>
  </Dialog>
</template>
