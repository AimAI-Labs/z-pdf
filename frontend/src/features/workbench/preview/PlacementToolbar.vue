<script setup lang="ts">
import { ChevronRight, Crosshair, X } from "@lucide/vue";
import { useTemplateRef } from "vue";
import { Button } from "@/components/ui/button";
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from "@/components/ui/collapsible";
import type { SignaturePlacement } from "../api";

const coordinateOpen = defineModel<boolean>("coordinateOpen", { required: true });

defineProps<{
  disabled: boolean;
  picking: boolean;
  firstCorner?: { pageNumber: number; coords: readonly [number, number] };
  placement?: SignaturePlacement;
  pagePlacement?: SignaturePlacement;
  pageNumber: number;
  hasActiveViewport: boolean;
  activePageReady: boolean;
}>();

const emit = defineEmits<{
  "toggle-picking": [];
  "clear-placement": [];
  "submit-coordinates": [coords: readonly [number, number, number, number]];
}>();

const coordinateLabels = ["左边界 X", "下边界 Y", "右边界 X", "上边界 Y"];
const placementToggle = useTemplateRef<HTMLButtonElement>("placementToggle");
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

function focusToggle() {
  placementToggle.value?.focus();
}

function focusCoordinateInput() {
  coordinateForm.value?.querySelector("input")?.focus();
}

defineExpose({ focusToggle, focusCoordinateInput });
</script>

<template>
  <div class="shrink-0 grid gap-2 border-b border-foreground/[0.06] bg-secondary px-4 py-2.5">
    <div class="flex flex-wrap items-center gap-2">
      <button
        ref="placementToggle"
        type="button"
        :aria-pressed="picking"
        :disabled="disabled"
        class="inline-flex min-h-8 items-center gap-1.5 rounded-sm border px-3 text-[12px] font-normal tracking-[-0.01em] transition-[color,background-color,border-color,transform] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-45 active:scale-[0.96] motion-reduce:active:scale-100"
        :class="
          picking
            ? 'border-primary bg-primary text-primary-foreground hover:bg-primary-focus'
            : 'border-input bg-card text-foreground hover:bg-muted hover:border-foreground/25'
        "
        @click="emit('toggle-picking')"
      >
        <Crosshair class="size-3.5" />
        在预览中选择章位
      </button>
      <Button
        v-if="placement"
        type="button"
        variant="ghost"
        size="sm"
        @click="emit('clear-placement')"
      >
        <X class="size-3.5" />
        清除章位
      </Button>
      <div class="text-[12px] text-muted-foreground" role="status">
        <template v-if="placement">
          章位在第 {{ placement.pageIndex + 1 }} 页 · PDF 坐标
          <span class="inline-block tabular-nums">
            左下角 ({{ placement.rect[0].toFixed(2) }}, {{ placement.rect[1].toFixed(2) }})
          </span>
          <span class="inline-block tabular-nums">
            右上角 ({{ placement.rect[2].toFixed(2) }}, {{ placement.rect[3].toFixed(2) }})
          </span>
        </template>
      </div>
    </div>

    <p v-if="picking" class="text-[12px] text-primary" role="status">
      <template v-if="firstCorner">
        已在第 {{ firstCorner.pageNumber }} 页选取首个角点（PDF 坐标 X
        {{ firstCorner.coords[0].toFixed(2) }}，Y {{ firstCorner.coords[1].toFixed(2) }}）。
        请选择同页的另一个角。
      </template>
      <template v-else>请在目标页面选择矩形的第一个角。</template>
    </p>

    <Collapsible v-if="hasActiveViewport" :key="pageNumber" v-model:open="coordinateOpen">
      <CollapsibleTrigger as-child>
        <button
          type="button"
          class="group inline-flex items-center gap-1 rounded-[5px] text-[12px] text-primary transition-colors duration-150 hover:text-primary-focus focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
        >
          <ChevronRight
            class="size-3.5 transition-transform duration-200 group-data-[state=open]:rotate-90 motion-reduce:transition-none"
          />
          输入第 {{ pageNumber }} 页的 PDF 坐标
        </button>
      </CollapsibleTrigger>
      <CollapsibleContent>
        <form
          ref="coordinateForm"
          class="mt-2.5 flex flex-wrap items-end gap-2.5 pt-0.5"
          @submit.prevent="enterCoordinates"
        >
          <label
            v-for="(label, index) in coordinateLabels"
            :key="label"
            class="grid gap-1 text-[12px] text-muted-foreground"
          >
            {{ label }}
            <input
              :name="String(index)"
              type="number"
              step="any"
              required
              :value="pagePlacement?.rect[index]"
              class="h-8 w-24 rounded-sm border border-input bg-card px-2.5 text-[12px] tabular-nums text-foreground transition-[border-color] duration-150 focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring"
            />
          </label>
          <Button type="submit" size="sm" variant="default" :disabled="!activePageReady">
            应用章位
          </Button>
        </form>
      </CollapsibleContent>
    </Collapsible>
  </div>
</template>
