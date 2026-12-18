<script setup lang="ts">
import { BookmarkPlus, Copy, Trash2 } from "@lucide/vue";
import { computed } from "vue";
import { Button } from "@/components/ui/button";
import ControlKindBadge from "./components/ControlKindBadge.vue";
import ControlOptionsSection from "./components/ControlOptionsSection.vue";
import PageLayerList from "./components/PageLayerList.vue";
import ComposerSelect from "./components/ComposerSelect.vue";
import TableBlockInspectorSection from "./components/TableBlockInspectorSection.vue";
import {
  FIELD_CLASS,
  FIELD_HINT_LABEL_CLASS,
  FIELD_LABEL_CLASS,
  FIELD_MONO_CLASS,
  SECTION_TITLE_CLASS,
} from "./composerUi";
import { FONT_OPTIONS, type FontFamily } from "./composerFonts";
import { clampControlNumericPatch, labelText } from "./controlFactory";
import type { CanvasControl, LabelPosition, TextAlign } from "./types";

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

const LABEL_POSITION_OPTIONS = [
  { value: "NONE", label: "不显示" },
  { value: "LEFT", label: "左侧" },
  { value: "TOP", label: "上方" },
];

const TEXT_ALIGN_OPTIONS = [
  { value: "LEFT", label: "左对齐" },
  { value: "CENTER", label: "居中" },
  { value: "RIGHT", label: "右对齐" },
];

const RADIO_DIRECTION_OPTIONS = [
  { value: "horizontal", label: "横向排列" },
  { value: "vertical", label: "纵向排列" },
];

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
  emit(
    "update",
    props.item.instanceId,
    clampControlNumericPatch(props.item, field, num, props.pageWidth, props.pageHeight),
  );
}
</script>

<template>
  <aside
    class="flex h-full min-h-0 w-[20rem] shrink-0 flex-col border-l border-border bg-card max-[1100px]:w-full max-[1100px]:border-l-0 max-[1100px]:overflow-y-auto max-[1100px]:[&_:is(input:not([type=checkbox]),select,[role=combobox])]:min-h-11 max-[1100px]:[&_:is(input:not([type=checkbox]),select,[role=combobox])]:text-base"
  >
    <div class="shrink-0 border-b border-foreground/[0.06] px-5 py-4">
      <div class="flex items-center justify-between gap-2">
        <h2 class="font-display text-[19px] font-semibold tracking-[-0.025em] text-foreground">
          {{ item ? "控件属性" : "当前页图层" }}
        </h2>
        <ControlKindBadge v-if="item" :kind="item.kind" full size="sm" />
      </div>
    </div>

    <template v-if="item">
      <div class="min-h-0 flex-1 space-y-6 overflow-y-auto p-5 text-[13px] max-[1100px]:min-h-44">
        <section class="space-y-3.5">
          <h3 :class="SECTION_TITLE_CLASS">基础标识</h3>
          <div class="space-y-1.5">
            <label for="insp-label" :class="FIELD_LABEL_CLASS">
              {{ item.kind === "LABEL" ? "控件名称（不显示在 PDF 中）" : "显示标签 / 名称" }}
            </label>
            <input
              id="insp-label"
              :value="item.label"
              type="text"
              :class="FIELD_CLASS"
              @input="
                emit('update', item.instanceId, {
                  label: ($event.target as HTMLInputElement).value,
                })
              "
            />
          </div>

          <div
            v-if="item.kind !== 'LABEL' && item.kind !== 'DIVIDER' && item.kind !== 'TABLE_BLOCK'"
            class="space-y-1.5"
          >
            <label for="insp-name" :class="FIELD_LABEL_CLASS">AcroForm 字段名</label>
            <input
              id="insp-name"
              :value="item.name"
              type="text"
              :class="FIELD_MONO_CLASS"
              @input="
                emit('update', item.instanceId, { name: ($event.target as HTMLInputElement).value })
              "
            />
          </div>

          <div v-if="item.kind !== 'DIVIDER'" class="space-y-1.5">
            <label for="insp-font-family" :class="FIELD_LABEL_CLASS">字体</label>
            <ComposerSelect
              id="insp-font-family"
              :model-value="item.fontFamily ?? 'DEFAULT'"
              :options="FONT_OPTIONS"
              aria-label="字体"
              @update:model-value="
                emit('update', item.instanceId, { fontFamily: $event as FontFamily })
              "
            />
            <p class="text-[12px] text-muted-foreground">
              画布使用本机字体预览，导出时缺字会尝试使用备用字体。
            </p>
          </div>

          <div v-if="supportsLabelLayout" class="grid grid-cols-2 gap-2.5">
            <div class="space-y-1.5">
              <label for="insp-label-pos" :class="FIELD_LABEL_CLASS">标签布局</label>
              <ComposerSelect
                id="insp-label-pos"
                :model-value="item.labelPosition ?? 'NONE'"
                :options="LABEL_POSITION_OPTIONS"
                aria-label="标签布局"
                @update:model-value="
                  emit('update', item.instanceId, {
                    labelPosition: $event as LabelPosition,
                  })
                "
              />
            </div>
            <div v-if="item.labelPosition === 'LEFT'" class="space-y-1.5">
              <label for="insp-label-width" :class="FIELD_LABEL_CLASS">标签宽 (pt)</label>
              <input
                id="insp-label-width"
                :value="item.labelWidth ?? 64"
                type="number"
                min="24"
                max="240"
                step="2"
                :class="FIELD_CLASS"
                @change="updateNumber('labelWidth', ($event.target as HTMLInputElement).value)"
              />
            </div>
          </div>
        </section>

        <section class="space-y-3.5 border-t border-foreground/[0.06] pt-5">
          <h3 :class="SECTION_TITLE_CLASS">位置与尺寸 (PDF pt)</h3>
          <div class="grid grid-cols-2 gap-2.5">
            <div class="space-y-1.5">
              <label for="insp-x" :class="FIELD_HINT_LABEL_CLASS">X 坐标</label>
              <input
                id="insp-x"
                :value="Math.round(item.x * 10) / 10"
                type="number"
                step="1"
                :class="FIELD_CLASS"
                @change="updateNumber('x', ($event.target as HTMLInputElement).value)"
              />
            </div>
            <div class="space-y-1.5">
              <label for="insp-y" :class="FIELD_HINT_LABEL_CLASS">Y 坐标</label>
              <input
                id="insp-y"
                :value="Math.round(item.y * 10) / 10"
                type="number"
                step="1"
                :class="FIELD_CLASS"
                @change="updateNumber('y', ($event.target as HTMLInputElement).value)"
              />
            </div>
            <div class="space-y-1.5">
              <label for="insp-w" :class="FIELD_HINT_LABEL_CLASS">宽度</label>
              <input
                id="insp-w"
                :value="Math.round(item.width * 10) / 10"
                type="number"
                min="20"
                step="1"
                :class="FIELD_CLASS"
                @change="updateNumber('width', ($event.target as HTMLInputElement).value)"
              />
            </div>
            <div class="space-y-1.5">
              <label for="insp-h" :class="FIELD_HINT_LABEL_CLASS">高度</label>
              <input
                id="insp-h"
                :value="Math.round(item.height * 10) / 10"
                type="number"
                min="8"
                step="1"
                :class="FIELD_CLASS"
                @change="updateNumber('height', ($event.target as HTMLInputElement).value)"
              />
            </div>
          </div>
        </section>

        <TableBlockInspectorSection
          v-if="item.kind === 'TABLE_BLOCK'"
          :item="item"
          @update="(id, patch) => emit('update', id, patch)"
        />

        <section
          v-else-if="item.kind !== 'DIVIDER'"
          class="space-y-3.5 border-t border-foreground/[0.06] pt-5"
        >
          <h3 :class="SECTION_TITLE_CLASS">内容与属性</h3>

          <div v-if="item.kind === 'CHECKBOX'" class="space-y-2.5">
            <div class="space-y-1.5">
              <label for="insp-placeholder" :class="FIELD_LABEL_CLASS"> 右侧勾选说明文字 </label>
              <input
                id="insp-placeholder"
                :value="item.placeholder ?? ''"
                type="text"
                :class="FIELD_CLASS"
                @input="
                  emit('update', item.instanceId, {
                    placeholder: ($event.target as HTMLInputElement).value,
                  })
                "
              />
            </div>
            <label class="flex cursor-pointer items-center gap-2 text-[13px] text-foreground">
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

          <div v-else-if="item.kind !== 'SIGNATURE'" class="space-y-1.5">
            <label for="insp-default" :class="FIELD_LABEL_CLASS">
              {{ item.kind === "LABEL" ? "显示文本内容" : "默认值" }}
            </label>
            <input
              id="insp-default"
              :value="
                item.kind === 'LABEL'
                  ? labelText(item)
                  : typeof item.defaultValue === 'string'
                    ? item.defaultValue
                    : ''
              "
              type="text"
              :class="FIELD_CLASS"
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
            class="space-y-1.5"
          >
            <label for="insp-hint" :class="FIELD_LABEL_CLASS">
              {{ item.kind === "SIGNATURE" ? "签章框提示文字" : "画布占位提示（不写入PDF值）" }}
            </label>
            <input
              id="insp-hint"
              :value="item.placeholder ?? ''"
              type="text"
              :class="FIELD_CLASS"
              @input="
                emit('update', item.instanceId, {
                  placeholder: ($event.target as HTMLInputElement).value,
                })
              "
            />
          </div>

          <div class="grid grid-cols-2 gap-2.5">
            <div class="space-y-1.5">
              <label for="insp-font-size" :class="FIELD_HINT_LABEL_CLASS"> 字号 (pt) </label>
              <input
                id="insp-font-size"
                :value="item.fontSize ?? 10.5"
                type="number"
                min="6"
                max="48"
                step="0.5"
                :class="FIELD_CLASS"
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
              class="space-y-1.5"
            >
              <label for="insp-align" :class="FIELD_HINT_LABEL_CLASS">文本对齐</label>
              <ComposerSelect
                id="insp-align"
                :model-value="item.align ?? 'LEFT'"
                :options="TEXT_ALIGN_OPTIONS"
                aria-label="文本对齐"
                @update:model-value="
                  emit('update', item.instanceId, { align: $event as TextAlign })
                "
              />
            </div>

            <div v-else-if="item.kind === 'RADIO'" class="space-y-1.5">
              <label for="insp-radio-dir" :class="FIELD_HINT_LABEL_CLASS">选项排列</label>
              <ComposerSelect
                id="insp-radio-dir"
                :model-value="item.radioDirection ?? 'horizontal'"
                :options="RADIO_DIRECTION_OPTIONS"
                aria-label="选项排列"
                @update:model-value="
                  emit('update', item.instanceId, {
                    radioDirection: $event as 'horizontal' | 'vertical',
                  })
                "
              />
            </div>
          </div>

          <div v-if="item.kind === 'LABEL'">
            <label class="flex cursor-pointer items-center gap-2 text-[13px] text-foreground">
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
            class="space-y-1.5"
          >
            <label for="insp-max-len" :class="FIELD_HINT_LABEL_CLASS">最大字符数</label>
            <input
              id="insp-max-len"
              :value="item.maxLength ?? ''"
              type="number"
              min="1"
              max="4096"
              placeholder="不限"
              :class="FIELD_CLASS"
              @change="updateNumber('maxLength', ($event.target as HTMLInputElement).value)"
            />
          </div>

          <div v-if="item.kind !== 'LABEL'" class="flex items-center gap-5 pt-1">
            <label class="flex cursor-pointer items-center gap-2 text-[13px] text-foreground">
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
            <label class="flex cursor-pointer items-center gap-2 text-[13px] text-foreground">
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

        <ControlOptionsSection
          v-if="hasOptions"
          :item="item"
          @update="(id, patch) => emit('update', id, patch)"
        />
      </div>

      <div class="shrink-0 space-y-2.5 border-t border-foreground/[0.06] bg-secondary/50 p-4">
        <Button
          type="button"
          variant="secondary-pill"
          size="sm"
          class="w-full justify-center whitespace-normal break-all"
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
            class="text-destructive hover:border-destructive/40 hover:bg-destructive/5 hover:text-destructive"
            @click="emit('remove', item.instanceId)"
          >
            <Trash2 class="size-3.5" />
            删除控件
          </Button>
        </div>
      </div>
    </template>

    <PageLayerList
      v-else
      :items="pageItems"
      @select="emit('select', $event)"
      @remove="emit('remove', $event)"
    />
  </aside>
</template>
