<script setup lang="ts">
import { BookmarkPlus, Copy, Layers, Plus, Trash2 } from "@lucide/vue";
import { computed } from "vue";
import { Button } from "@/components/ui/button";
import { CONTROL_KIND_META } from "./presets";
import type {
  BlockField,
  BlockText,
  CanvasControl,
  ControlOption,
  LabelPosition,
  TextAlign,
} from "./types";

const props = defineProps<{
  item: CanvasControl | null;
  pageItems: CanvasControl[];
  pageWidth: number;
  pageHeight: number;
  activeFolderName: string;
}>();

const emit = defineEmits<{
  select: [instanceId: string];
  update: [instanceId: string, patch: Partial<CanvasControl>];
  duplicate: [instanceId: string];
  saveToFolder: [item: CanvasControl];
  remove: [instanceId: string];
}>();

const hasOptions = computed(() => props.item?.kind === "SELECT" || props.item?.kind === "RADIO");

const supportsLabelLayout = computed(
  () =>
    props.item &&
    props.item.kind !== "LABEL" &&
    props.item.kind !== "DIVIDER" &&
    props.item.kind !== "CHECKBOX" &&
    props.item.kind !== "TABLE_BLOCK",
);

function updateNumber(
  field: "x" | "y" | "width" | "height" | "fontSize" | "maxLength" | "labelWidth",
  raw: string,
) {
  if (!props.item) return;
  const num = Number.parseFloat(raw);
  if (!Number.isFinite(num)) return;
  if (field === "x") {
    emit("update", props.item.instanceId, {
      x: Math.max(0, Math.min(num, Math.max(0, props.pageWidth - props.item.width))),
    });
  } else if (field === "y") {
    emit("update", props.item.instanceId, {
      y: Math.max(0, Math.min(num, Math.max(0, props.pageHeight - props.item.height))),
    });
  } else if (field === "width") {
    emit("update", props.item.instanceId, {
      width: Math.max(20, Math.min(num, props.pageWidth - props.item.x)),
    });
  } else if (field === "height") {
    emit("update", props.item.instanceId, {
      height: Math.max(8, Math.min(num, props.pageHeight - props.item.y)),
    });
  } else if (field === "fontSize") {
    emit("update", props.item.instanceId, { fontSize: Math.max(6, Math.min(num, 48)) });
  } else if (field === "maxLength") {
    emit("update", props.item.instanceId, {
      maxLength: Math.max(1, Math.min(Math.round(num), 4096)),
    });
  } else if (field === "labelWidth") {
    emit("update", props.item.instanceId, { labelWidth: Math.max(24, Math.min(num, 240)) });
  }
}

function updateOption(index: number, key: "value" | "label", val: string) {
  if (!props.item) return;
  const next: ControlOption[] = (props.item.options ?? []).map((opt, idx) =>
    idx === index ? { ...opt, [key]: val } : { ...opt },
  );
  emit("update", props.item.instanceId, { options: next });
}

function addOption() {
  if (!props.item) return;
  const current = props.item.options ?? [];
  const nextIdx = current.length + 1;
  emit("update", props.item.instanceId, {
    options: [...current, { value: `opt_${nextIdx}`, label: `选项 ${nextIdx}` }],
  });
}

function removeOption(index: number) {
  if (!props.item) return;
  const current = props.item.options ?? [];
  if (current.length <= 1) return;
  emit("update", props.item.instanceId, {
    options: current.filter((_, idx) => idx !== index),
  });
}

function updateBorderWidth(raw: string) {
  if (!props.item) return;
  const num = Number.parseFloat(raw);
  if (!Number.isFinite(num)) return;
  emit("update", props.item.instanceId, { borderWidth: Math.max(0, Math.min(num, 4)) });
}

function updateBlockText(index: number, patch: Partial<BlockText>) {
  if (!props.item) return;
  const next = (props.item.blockTexts ?? []).map((bt, idx) =>
    idx === index ? { ...bt, ...patch } : { ...bt },
  );
  emit("update", props.item.instanceId, { blockTexts: next });
}

function removeBlockText(index: number) {
  if (!props.item) return;
  emit("update", props.item.instanceId, {
    blockTexts: (props.item.blockTexts ?? []).filter((_, idx) => idx !== index),
  });
}

function updateBlockField(index: number, patch: Partial<BlockField>) {
  if (!props.item) return;
  const next = (props.item.blockFields ?? []).map((bf, idx) =>
    idx === index ? { ...bf, ...patch } : { ...bf },
  );
  emit("update", props.item.instanceId, { blockFields: next });
}

function removeBlockField(index: number) {
  if (!props.item) return;
  emit("update", props.item.instanceId, {
    blockFields: (props.item.blockFields ?? []).filter((_, idx) => idx !== index),
  });
}
</script>

<template>
  <aside
    class="flex h-full min-h-0 w-[18.5rem] shrink-0 flex-col border-l border-border bg-card max-[1100px]:w-full max-[1100px]:border-l-0 max-[1100px]:border-t"
  >
    <div class="shrink-0 border-b border-foreground/[0.06] px-4 py-3">
      <div class="flex items-center justify-between gap-2">
        <h2 class="text-[14px] font-semibold tracking-[-0.014em] text-foreground">
          {{ item ? "控件属性" : "当前页图层" }}
        </h2>
        <span
          v-if="item"
          :class="[
            'inline-flex items-center rounded border px-1.5 py-0.5 text-[11px] font-medium',
            CONTROL_KIND_META[item.kind].badgeClass,
          ]"
        >
          {{ CONTROL_KIND_META[item.kind].label }}
        </span>
      </div>
    </div>

    <!-- 已选中控件属性面板 -->
    <template v-if="item">
      <div class="min-h-0 flex-1 space-y-5 overflow-y-auto p-4 text-[13px]">
        <!-- 基本信息 -->
        <section class="space-y-3">
          <h3 class="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
            基础标识
          </h3>
          <div class="space-y-1">
            <label for="insp-label" class="block text-[12px] font-medium text-foreground">
              显示标签 / 名称
            </label>
            <input
              id="insp-label"
              :value="item.label"
              type="text"
              class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[13px] focus-visible:outline-2 focus-visible:outline-ring"
              @input="
                emit('update', item.instanceId, {
                  label: ($event.target as HTMLInputElement).value,
                })
              "
            />
          </div>

          <div
            v-if="item.kind !== 'LABEL' && item.kind !== 'DIVIDER' && item.kind !== 'TABLE_BLOCK'"
            class="space-y-1"
          >
            <label for="insp-name" class="block text-[12px] font-medium text-foreground">
              AcroForm 字段名
            </label>
            <input
              id="insp-name"
              :value="item.name"
              type="text"
              class="h-8 w-full rounded-sm border border-input bg-background px-2.5 font-mono text-[12px] focus-visible:outline-2 focus-visible:outline-ring"
              @input="
                emit('update', item.instanceId, { name: ($event.target as HTMLInputElement).value })
              "
            />
          </div>

          <div v-if="supportsLabelLayout" class="grid grid-cols-2 gap-2">
            <div class="space-y-1">
              <label for="insp-label-pos" class="block text-[12px] font-medium text-foreground">
                标签布局
              </label>
              <select
                id="insp-label-pos"
                :value="item.labelPosition ?? 'NONE'"
                class="h-8 w-full rounded-sm border border-input bg-background px-2 text-[12px] focus-visible:outline-2 focus-visible:outline-ring"
                @change="
                  emit('update', item.instanceId, {
                    labelPosition: ($event.target as HTMLSelectElement).value as LabelPosition,
                  })
                "
              >
                <option value="NONE">不显示</option>
                <option value="LEFT">左侧</option>
                <option value="TOP">上方</option>
              </select>
            </div>
            <div v-if="item.labelPosition === 'LEFT'" class="space-y-1">
              <label for="insp-label-width" class="block text-[12px] font-medium text-foreground">
                标签宽 (pt)
              </label>
              <input
                id="insp-label-width"
                :value="item.labelWidth ?? 64"
                type="number"
                min="24"
                max="240"
                step="2"
                class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] tabular-nums focus-visible:outline-2 focus-visible:outline-ring"
                @change="updateNumber('labelWidth', ($event.target as HTMLInputElement).value)"
              />
            </div>
          </div>
        </section>

        <!-- 坐标与尺寸 -->
        <section class="space-y-2.5 border-t border-foreground/[0.06] pt-4">
          <h3 class="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
            位置与尺寸 (PDF pt)
          </h3>
          <div class="grid grid-cols-2 gap-2">
            <div class="space-y-1">
              <label for="insp-x" class="block text-[11px] text-muted-foreground">X 坐标</label>
              <input
                id="insp-x"
                :value="Math.round(item.x * 10) / 10"
                type="number"
                step="1"
                class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] tabular-nums focus-visible:outline-2 focus-visible:outline-ring"
                @change="updateNumber('x', ($event.target as HTMLInputElement).value)"
              />
            </div>
            <div class="space-y-1">
              <label for="insp-y" class="block text-[11px] text-muted-foreground">Y 坐标</label>
              <input
                id="insp-y"
                :value="Math.round(item.y * 10) / 10"
                type="number"
                step="1"
                class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] tabular-nums focus-visible:outline-2 focus-visible:outline-ring"
                @change="updateNumber('y', ($event.target as HTMLInputElement).value)"
              />
            </div>
            <div class="space-y-1">
              <label for="insp-w" class="block text-[11px] text-muted-foreground">宽度</label>
              <input
                id="insp-w"
                :value="Math.round(item.width * 10) / 10"
                type="number"
                min="20"
                step="1"
                class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] tabular-nums focus-visible:outline-2 focus-visible:outline-ring"
                @change="updateNumber('width', ($event.target as HTMLInputElement).value)"
              />
            </div>
            <div class="space-y-1">
              <label for="insp-h" class="block text-[11px] text-muted-foreground">高度</label>
              <input
                id="insp-h"
                :value="Math.round(item.height * 10) / 10"
                type="number"
                min="8"
                step="1"
                class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] tabular-nums focus-visible:outline-2 focus-visible:outline-ring"
                @change="updateNumber('height', ($event.target as HTMLInputElement).value)"
              />
            </div>
          </div>
        </section>

        <!-- 表格区块专属属性 -->
        <section
          v-if="item.kind === 'TABLE_BLOCK'"
          class="space-y-4 border-t border-foreground/[0.06] pt-4"
        >
          <div class="space-y-1">
            <label for="insp-border-w" class="block text-[12px] font-medium text-foreground">
              外边框线宽 (pt)
            </label>
            <input
              id="insp-border-w"
              :value="item.borderWidth ?? 0.75"
              type="number"
              min="0"
              max="4"
              step="0.25"
              class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] tabular-nums focus-visible:outline-2 focus-visible:outline-ring"
              @change="updateBorderWidth(($event.target as HTMLInputElement).value)"
            />
          </div>

          <div class="space-y-2">
            <h3 class="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
              格内静态文字 ({{ item.blockTexts?.length ?? 0 }})
            </h3>
            <p v-if="!item.blockTexts?.length" class="text-[12px] text-muted-foreground">
              当前区块暂无静态文本。
            </p>
            <div v-else class="space-y-1.5">
              <div
                v-for="(bt, idx) in item.blockTexts"
                :key="idx"
                class="flex items-center gap-1.5"
              >
                <input
                  :value="bt.text"
                  type="text"
                  aria-label="格内文字内容"
                  class="h-7 min-w-0 flex-1 rounded-sm border border-input bg-background px-2 text-[12px]"
                  @input="updateBlockText(idx, { text: ($event.target as HTMLInputElement).value })"
                />
                <button
                  type="button"
                  class="flex size-7 shrink-0 items-center justify-center rounded-sm text-muted-foreground hover:bg-destructive/10 hover:text-destructive"
                  aria-label="删除此行文字"
                  @click="removeBlockText(idx)"
                >
                  <Trash2 class="size-3.5" />
                </button>
              </div>
            </div>
          </div>

          <div class="space-y-2">
            <h3 class="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
              格内填报项 ({{ item.blockFields?.length ?? 0 }})
            </h3>
            <p v-if="!item.blockFields?.length" class="text-[12px] text-muted-foreground">
              当前区块暂无交互填报项。
            </p>
            <div v-else class="space-y-2">
              <div
                v-for="(bf, idx) in item.blockFields"
                :key="idx"
                class="space-y-1.5 rounded-sm border border-border bg-background/60 p-2"
              >
                <div class="flex items-center justify-between gap-1.5">
                  <span
                    :class="[
                      'inline-flex shrink-0 items-center rounded border px-1.5 py-0.5 text-[10px] font-medium',
                      CONTROL_KIND_META[bf.kind].badgeClass,
                    ]"
                  >
                    {{ CONTROL_KIND_META[bf.kind].shortLabel }}
                  </span>
                  <button
                    type="button"
                    class="flex size-6 shrink-0 items-center justify-center rounded-sm text-muted-foreground hover:bg-destructive/10 hover:text-destructive"
                    aria-label="删除填报项"
                    @click="removeBlockField(idx)"
                  >
                    <Trash2 class="size-3" />
                  </button>
                </div>
                <input
                  :value="bf.label"
                  type="text"
                  aria-label="填报项标签"
                  placeholder="显示标签"
                  class="h-7 w-full rounded-sm border border-input bg-background px-2 text-[12px]"
                  @input="
                    updateBlockField(idx, { label: ($event.target as HTMLInputElement).value })
                  "
                />
                <input
                  :value="bf.name"
                  type="text"
                  aria-label="填报项字段名"
                  placeholder="AcroForm 字段名"
                  class="h-7 w-full rounded-sm border border-input bg-background px-2 font-mono text-[11px]"
                  @input="
                    updateBlockField(idx, { name: ($event.target as HTMLInputElement).value })
                  "
                />
              </div>
            </div>
          </div>
        </section>

        <!-- 内容、样式与校验 -->
        <section
          v-else-if="item.kind !== 'DIVIDER'"
          class="space-y-3 border-t border-foreground/[0.06] pt-4"
        >
          <h3 class="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
            内容与属性
          </h3>

          <div v-if="item.kind === 'CHECKBOX'" class="space-y-2">
            <div class="space-y-1">
              <label for="insp-placeholder" class="block text-[12px] font-medium text-foreground">
                右侧勾选说明文字
              </label>
              <input
                id="insp-placeholder"
                :value="item.placeholder ?? ''"
                type="text"
                class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] focus-visible:outline-2 focus-visible:outline-ring"
                @input="
                  emit('update', item.instanceId, {
                    placeholder: ($event.target as HTMLInputElement).value,
                  })
                "
              />
            </div>
            <label class="flex cursor-pointer items-center gap-2 text-[12px]">
              <input
                type="checkbox"
                :checked="item.defaultValue === true"
                class="size-4 accent-primary"
                @change="
                  emit('update', item.instanceId, {
                    defaultValue: ($event.target as HTMLInputElement).checked,
                  })
                "
              />
              默认勾选
            </label>
          </div>

          <div v-else-if="item.kind !== 'SIGNATURE'" class="space-y-1">
            <label for="insp-default" class="block text-[12px] font-medium text-foreground">
              {{ item.kind === "LABEL" ? "显示文本内容" : "默认值" }}
            </label>
            <input
              id="insp-default"
              :value="typeof item.defaultValue === 'string' ? item.defaultValue : ''"
              type="text"
              class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] focus-visible:outline-2 focus-visible:outline-ring"
              @input="
                emit('update', item.instanceId, {
                  defaultValue: ($event.target as HTMLInputElement).value,
                })
              "
            />
          </div>

          <div
            v-if="
              item.kind === 'TEXT' ||
              item.kind === 'TEXTAREA' ||
              item.kind === 'DATE' ||
              item.kind === 'SIGNATURE'
            "
            class="space-y-1"
          >
            <label for="insp-hint" class="block text-[12px] font-medium text-foreground">
              {{ item.kind === "SIGNATURE" ? "签章框提示文字" : "画布占位提示（不写入PDF值）" }}
            </label>
            <input
              id="insp-hint"
              :value="item.placeholder ?? ''"
              type="text"
              class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] focus-visible:outline-2 focus-visible:outline-ring"
              @input="
                emit('update', item.instanceId, {
                  placeholder: ($event.target as HTMLInputElement).value,
                })
              "
            />
          </div>

          <div class="grid grid-cols-2 gap-2">
            <div class="space-y-1">
              <label for="insp-font-size" class="block text-[12px] text-muted-foreground"
                >字号 (pt)</label
              >
              <input
                id="insp-font-size"
                :value="item.fontSize ?? 10.5"
                type="number"
                min="6"
                max="48"
                step="0.5"
                class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] tabular-nums focus-visible:outline-2 focus-visible:outline-ring"
                @change="updateNumber('fontSize', ($event.target as HTMLInputElement).value)"
              />
            </div>

            <div
              v-if="
                item.kind === 'LABEL' ||
                item.kind === 'TEXT' ||
                item.kind === 'TEXTAREA' ||
                item.kind === 'DATE'
              "
              class="space-y-1"
            >
              <label for="insp-align" class="block text-[12px] text-muted-foreground"
                >文本对齐</label
              >
              <select
                id="insp-align"
                :value="item.align ?? 'LEFT'"
                class="h-8 w-full rounded-sm border border-input bg-background px-2 text-[12px] focus-visible:outline-2 focus-visible:outline-ring"
                @change="
                  emit('update', item.instanceId, {
                    align: ($event.target as HTMLSelectElement).value as TextAlign,
                  })
                "
              >
                <option value="LEFT">左对齐</option>
                <option value="CENTER">居中</option>
                <option value="RIGHT">右对齐</option>
              </select>
            </div>

            <div v-else-if="item.kind === 'RADIO'" class="space-y-1">
              <label for="insp-radio-dir" class="block text-[12px] text-muted-foreground"
                >选项排列</label
              >
              <select
                id="insp-radio-dir"
                :value="item.radioDirection ?? 'horizontal'"
                class="h-8 w-full rounded-sm border border-input bg-background px-2 text-[12px] focus-visible:outline-2 focus-visible:outline-ring"
                @change="
                  emit('update', item.instanceId, {
                    radioDirection: ($event.target as HTMLSelectElement).value as
                      | 'horizontal'
                      | 'vertical',
                  })
                "
              >
                <option value="horizontal">横向排列</option>
                <option value="vertical">纵向排列</option>
              </select>
            </div>
          </div>

          <div v-if="item.kind === 'LABEL'" class="pt-0.5">
            <label class="flex cursor-pointer items-center gap-2 text-[12px]">
              <input
                type="checkbox"
                :checked="Boolean(item.bold)"
                class="size-4 accent-primary"
                @change="
                  emit('update', item.instanceId, {
                    bold: ($event.target as HTMLInputElement).checked,
                  })
                "
              />
              加粗字体
            </label>
          </div>

          <div
            v-if="item.kind === 'TEXT' || item.kind === 'TEXTAREA' || item.kind === 'DATE'"
            class="space-y-1"
          >
            <label for="insp-max-len" class="block text-[12px] text-muted-foreground"
              >最大字符数</label
            >
            <input
              id="insp-max-len"
              :value="item.maxLength ?? ''"
              type="number"
              min="1"
              max="4096"
              placeholder="不限"
              class="h-8 w-full rounded-sm border border-input bg-background px-2.5 text-[12px] tabular-nums focus-visible:outline-2 focus-visible:outline-ring"
              @change="updateNumber('maxLength', ($event.target as HTMLInputElement).value)"
            />
          </div>

          <div v-if="item.kind !== 'LABEL'" class="flex items-center gap-4 pt-1">
            <label class="flex cursor-pointer items-center gap-1.5 text-[12px]">
              <input
                type="checkbox"
                :checked="item.required"
                class="size-4 accent-primary"
                @change="
                  emit('update', item.instanceId, {
                    required: ($event.target as HTMLInputElement).checked,
                  })
                "
              />
              必填字段
            </label>
            <label class="flex cursor-pointer items-center gap-1.5 text-[12px]">
              <input
                type="checkbox"
                :checked="item.readOnly"
                class="size-4 accent-primary"
                @change="
                  emit('update', item.instanceId, {
                    readOnly: ($event.target as HTMLInputElement).checked,
                  })
                "
              />
              只读锁定
            </label>
          </div>
        </section>

        <!-- 选项列表（单选 / 下拉） -->
        <section v-if="hasOptions" class="space-y-2.5 border-t border-foreground/[0.06] pt-4">
          <div class="flex items-center justify-between">
            <h3 class="text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
              选项配置
            </h3>
            <Button type="button" variant="ghost" size="xs" @click="addOption">
              <Plus class="size-3.5" />
              添加选项
            </Button>
          </div>
          <div class="space-y-1.5">
            <div
              v-for="(opt, idx) in item.options ?? []"
              :key="idx"
              class="flex items-center gap-1.5"
            >
              <input
                :value="opt.label"
                type="text"
                aria-label="选项显示文字"
                placeholder="显示名"
                class="h-7 min-w-0 flex-1 rounded-sm border border-input bg-background px-2 text-[12px]"
                @input="updateOption(idx, 'label', ($event.target as HTMLInputElement).value)"
              />
              <input
                :value="opt.value"
                type="text"
                aria-label="选项导出值"
                placeholder="导出值"
                class="h-7 w-20 rounded-sm border border-input bg-background px-2 font-mono text-[11px]"
                @input="updateOption(idx, 'value', ($event.target as HTMLInputElement).value)"
              />
              <button
                type="button"
                class="flex size-7 shrink-0 items-center justify-center rounded-sm text-muted-foreground hover:bg-destructive/10 hover:text-destructive disabled:opacity-40"
                :disabled="(item.options?.length ?? 0) <= 1"
                aria-label="删除选项"
                @click="removeOption(idx)"
              >
                <Trash2 class="size-3.5" />
              </button>
            </div>
          </div>
        </section>
      </div>

      <div class="shrink-0 space-y-2 border-t border-foreground/[0.06] bg-secondary/60 p-3.5">
        <Button
          type="button"
          variant="secondary"
          size="sm"
          class="w-full justify-center"
          @click="emit('saveToFolder', item)"
        >
          <BookmarkPlus class="size-3.5" />
          存入「{{ activeFolderName }}」以便复用
        </Button>
        <div class="grid grid-cols-2 gap-2">
          <Button
            type="button"
            variant="outline"
            size="sm"
            @click="emit('duplicate', item.instanceId)"
          >
            <Copy class="size-3.5" />
            复制一份
          </Button>
          <Button
            type="button"
            variant="outline"
            size="sm"
            class="text-destructive hover:border-destructive/40 hover:bg-destructive/5"
            @click="emit('remove', item.instanceId)"
          >
            <Trash2 class="size-3.5" />
            删除控件
          </Button>
        </div>
      </div>
    </template>

    <!-- 未选中控件时展示本页图层列表 -->
    <div v-else class="flex min-h-0 flex-1 flex-col">
      <div
        v-if="pageItems.length === 0"
        class="flex flex-1 flex-col items-center justify-center gap-2 p-6 text-center"
      >
        <Layers class="size-6 text-muted-foreground" />
        <p class="text-[13px] font-medium text-foreground">画布尚无控件</p>
        <p class="text-[12px] leading-relaxed text-muted-foreground">
          从左侧点击或拖拽控件到白纸画布上，即可调整位置、编辑属性并拼装导出为 PDF。
        </p>
      </div>

      <ul v-else class="min-h-0 flex-1 divide-y divide-border overflow-y-auto">
        <li
          v-for="el in pageItems"
          :key="el.instanceId"
          class="flex items-center justify-between gap-2 px-3.5 py-2.5 hover:bg-muted/70"
        >
          <button
            type="button"
            class="flex min-w-0 flex-1 items-center gap-2 text-left"
            @click="emit('select', el.instanceId)"
          >
            <span
              :class="[
                'inline-flex shrink-0 items-center rounded border px-1.5 py-0.5 text-[10px] font-medium',
                CONTROL_KIND_META[el.kind].badgeClass,
              ]"
            >
              {{ CONTROL_KIND_META[el.kind].shortLabel }}
            </span>
            <div class="min-w-0 flex-1">
              <div class="truncate text-[12px] font-medium text-foreground">
                {{ el.label || el.name }}
              </div>
              <div class="truncate font-mono text-[10px] text-muted-foreground">
                {{ Math.round(el.x) }},{{ Math.round(el.y) }} · {{ Math.round(el.width) }}×{{
                  Math.round(el.height)
                }}
              </div>
            </div>
          </button>
          <button
            type="button"
            class="flex size-7 shrink-0 items-center justify-center rounded-sm text-muted-foreground hover:bg-destructive/10 hover:text-destructive"
            aria-label="删除此控件"
            @click="emit('remove', el.instanceId)"
          >
            <Trash2 class="size-3.5" />
          </button>
        </li>
      </ul>
    </div>
  </aside>
</template>
