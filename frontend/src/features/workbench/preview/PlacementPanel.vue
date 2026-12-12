<script setup lang="ts">
import { Crosshair, X } from "@lucide/vue";
import { computed, useTemplateRef } from "vue";
import { Button } from "@/components/ui/button";
import type { SignaturePlacement } from "../api";
import CopyCodePopover from "../components/CopyCodePopover.vue";
import { buildPlacementSnippets } from "../fields/codeGenTools";

const props = defineProps<{
  disabled: boolean;
  picking: boolean;
  firstCorner?: { pageNumber: number; coords: readonly [number, number] };
  placement?: SignaturePlacement;
  pagePlacement?: SignaturePlacement;
  pageNumber: number;
  pageSize?: { width: number; height: number };
  hasActiveViewport: boolean;
  activePageReady: boolean;
}>();

const placementSnippets = computed(() =>
  props.placement ? buildPlacementSnippets(props.placement, props.pageSize) : [],
);

const emit = defineEmits<{
  "toggle-picking": [];
  "clear-placement": [];
  "submit-coordinates": [coords: readonly [number, number, number, number]];
  close: [];
}>();

const coordinateGroups = [
  { title: "左下角", labels: ["左边界 X", "下边界 Y"], indexes: [0, 1] },
  { title: "右上角", labels: ["右边界 X", "上边界 Y"], indexes: [2, 3] },
] as const;

const pickingButton = useTemplateRef<HTMLButtonElement>("pickingButton");
const coordinateForm = useTemplateRef<HTMLFormElement>("coordinateForm");

function enterCoordinates(event: SubmitEvent) {
  if (!(event.currentTarget instanceof HTMLFormElement)) return;
  const fields = new FormData(event.currentTarget);
  const coordinate = (index: number) => {
    const value = fields.get(String(index));
    return typeof value === "string" && value !== "" ? Number(value) : NaN;
  };
  emit("submit-coordinates", [coordinate(0), coordinate(1), coordinate(2), coordinate(3)]);
}

function focusPickingButton() {
  pickingButton.value?.focus();
}

function focusCoordinateInput() {
  coordinateForm.value?.querySelector("input")?.focus();
}

defineExpose({ focusPickingButton, focusCoordinateInput });
</script>

<template>
  <section
    role="dialog"
    aria-label="章位定位"
    class="apple-frosted-white apple-overlay-shadow grid gap-3 rounded-[14px] border border-foreground/[0.08] p-3.5"
  >
    <header class="flex items-start justify-between gap-2">
      <div class="grid gap-1">
        <h3 class="text-[13px] font-semibold tracking-[-0.014em] text-foreground">章位定位</h3>
        <p class="text-[11px] leading-relaxed text-muted-foreground">
          框选两个对角点，或直接输入 PDF 坐标（单位 pt，原点在页面左下角）。
        </p>
      </div>
      <button
        type="button"
        aria-label="关闭章位定位"
        title="关闭"
        class="inline-flex size-6 shrink-0 items-center justify-center rounded-[6px] text-muted-foreground transition-[color,background-color] duration-150 hover:bg-foreground/[0.06] hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring pointer-coarse:size-11"
        @click="emit('close')"
      >
        <X class="size-3.5" />
      </button>
    </header>

    <div class="flex flex-wrap items-center gap-1.5">
      <button
        ref="pickingButton"
        type="button"
        :aria-pressed="picking"
        :disabled="disabled"
        class="inline-flex min-h-7 items-center gap-1.5 rounded-[8px] border px-2.5 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,border-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-45 active:scale-[0.96] motion-reduce:active:scale-100"
        :class="
          picking
            ? 'border-primary bg-primary text-primary-foreground hover:bg-primary-focus'
            : 'border-input bg-card text-foreground hover:border-foreground/25 hover:bg-muted'
        "
        @click="emit('toggle-picking')"
      >
        <Crosshair class="size-3.5 shrink-0" />
        {{ picking ? "取消框选" : "在预览中选择章位" }}
      </button>
      <Button
        v-if="placement"
        type="button"
        variant="ghost"
        size="sm"
        class="h-7"
        @click="emit('clear-placement')"
      >
        <X class="size-3.5" />
        清除章位
      </Button>
      <CopyCodePopover
        v-if="placement"
        :items="placementSnippets"
        label="复制坐标/代码"
        side="top"
        align="end"
      />
    </div>

    <p v-if="picking" class="text-[11px] leading-relaxed text-primary" role="status">
      <template v-if="firstCorner">
        已在第 {{ firstCorner.pageNumber }} 页选取首个角点（X
        {{ firstCorner.coords[0].toFixed(2) }}，Y {{ firstCorner.coords[1].toFixed(2) }}），请在
        同一页选择另一个对角点。
      </template>
      <template v-else>请在目标页面依次点选矩形的两个对角点，Esc 可退出框选。</template>
    </p>
    <p v-else-if="placement" class="grid gap-0.5 text-[11px] leading-relaxed text-muted-foreground">
      <span>章位在第 {{ placement.pageIndex + 1 }} 页 · PDF 坐标</span>
      <span class="tabular-nums">
        左下角 ({{ placement.rect[0].toFixed(2) }}, {{ placement.rect[1].toFixed(2) }}) · 右上角 ({{
          placement.rect[2].toFixed(2)
        }}, {{ placement.rect[3].toFixed(2) }})
      </span>
    </p>

    <div v-if="hasActiveViewport" class="grid gap-2.5 border-t border-foreground/[0.06] pt-3">
      <span class="text-[11px] font-medium text-foreground"> 第 {{ pageNumber }} 页 PDF 坐标 </span>
      <form ref="coordinateForm" class="grid gap-2.5" @submit.prevent="enterCoordinates">
        <div v-for="group in coordinateGroups" :key="group.title" class="grid gap-x-2 gap-y-1.5">
          <span class="text-[11px] text-muted-foreground">{{ group.title }}</span>
          <div class="grid grid-cols-2 gap-2">
            <label
              v-for="(label, offset) in group.labels"
              :key="label"
              class="grid gap-1 text-[11px] text-muted-foreground"
            >
              {{ label }}
              <input
                :name="String(group.indexes[offset])"
                type="number"
                step="any"
                inputmode="decimal"
                required
                :value="pagePlacement?.rect[group.indexes[offset]]"
                class="h-8 w-full rounded-sm border border-input bg-card px-2 text-[12px] tabular-nums text-foreground transition-[border-color] duration-150 focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring"
              />
            </label>
          </div>
        </div>
        <Button type="submit" size="sm" variant="default" :disabled="!activePageReady">
          应用章位
        </Button>
      </form>
    </div>
    <p v-else class="text-[11px] leading-relaxed text-muted-foreground">
      当前页画布尚未就绪，暂时无法输入坐标。
    </p>
  </section>
</template>

<style scoped>
input[type="number"] {
  appearance: textfield;
  -moz-appearance: textfield;
}
input[type="number"]::-webkit-inner-spin-button,
input[type="number"]::-webkit-outer-spin-button {
  -webkit-appearance: none;
  margin: 0;
}
</style>
