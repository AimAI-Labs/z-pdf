<script setup lang="ts">
import { autoUpdate, flip, hide, offset, shift, size, useFloating } from "@floating-ui/vue";
import { AlignCenter, AlignLeft, AlignRight, Bold, Copy, Pencil, Star, Trash2 } from "@lucide/vue";
import { ToolbarButton, ToolbarRoot, ToolbarSeparator } from "reka-ui";
import { computed, ref, useTemplateRef, watch } from "vue";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { cn } from "@/lib/utils";
import { CAPSULE_ICON_BUTTON_CLASS } from "../composerUi";
import { CONTROL_KIND_META } from "../presets";
import type { CanvasControl } from "../types";
import CanvasQuickEdit from "./CanvasQuickEdit.vue";

const props = defineProps<{
  item: CanvasControl;
  stage: HTMLElement;
  pageWidth: number;
  pageHeight: number;
  favorited: boolean;
}>();

const emit = defineEmits<{
  update: [patch: Partial<CanvasControl>];
  duplicate: [];
  toggleFavorite: [];
  remove: [];
}>();

const alignments = [
  { value: "LEFT", icon: AlignLeft, label: "左对齐" },
  { value: "CENTER", icon: AlignCenter, label: "居中" },
  { value: "RIGHT", icon: AlignRight, label: "右对齐" },
] as const;
const flags = [
  { key: "required", label: "必填" },
  { key: "readOnly", label: "只读" },
] as const;
const iconButton = cn(
  CAPSULE_ICON_BUTTON_CLASS,
  "size-7 shrink text-foreground pointer-coarse:size-10 aria-pressed:bg-primary/12 aria-pressed:text-primary",
);
const isField = computed(() => !["LABEL", "TABLE_BLOCK", "DIVIDER"].includes(props.item.kind));
const editing = ref(false);
const anchor = useTemplateRef("anchor");
const floating = useTemplateRef("floating");
const bounds = { boundary: props.stage, padding: 8 };
const { floatingStyles, isPositioned, middlewareData, placement } = useFloating(anchor, floating, {
  strategy: "fixed",
  placement: "top",
  whileElementsMounted: autoUpdate,
  middleware: [
    offset(12),
    flip({ ...bounds, crossAxis: false }),
    shift({ ...bounds, crossAxis: true }),
    size({
      ...bounds,
      apply: ({ elements, availableWidth }) => {
        elements.floating.style.maxWidth = `${availableWidth}px`;
      },
    }),
    hide({ boundary: props.stage }),
  ],
});
const hidden = computed(() => !isPositioned.value || middlewareData.value.hide?.referenceHidden);
watch(hidden, (value) => {
  if (value) editing.value = false;
});
</script>

<template>
  <span ref="anchor" aria-hidden="true" class="pointer-events-none absolute inset-0" />
  <div
    ref="floating"
    :style="floatingStyles"
    class="w-max cursor-default group-has-[input]:hidden"
    :class="{ invisible: hidden }"
    @pointerdown.stop
    @click.stop
  >
    <ToolbarRoot
      loop
      aria-label="控件快捷操作"
      class="apple-frosted-white apple-overlay-shadow flex items-center gap-0.5 rounded-[12px] border border-foreground/[0.08] p-1 text-[11px] font-medium whitespace-nowrap fade-in-0 zoom-in-95 duration-180 ease-[cubic-bezier(0.16,1,0.3,1)] motion-reduce:duration-100 [&_svg]:size-3.5"
      :class="[
        !hidden && 'animate-in',
        placement === 'top'
          ? 'origin-bottom slide-in-from-bottom-1'
          : 'origin-top slide-in-from-top-1',
      ]"
    >
      <Popover v-model:open="editing">
        <PopoverTrigger as-child>
          <ToolbarButton
            :class="
              cn(
                iconButton,
                'w-auto shrink-0 gap-1 bg-primary/10 px-2 text-primary hover:bg-primary/15 hover:text-primary pointer-coarse:w-auto',
              )
            "
            aria-label="快速编辑"
            :title="`快速编辑${CONTROL_KIND_META[item.kind].shortLabel} · ${item.name}`"
          >
            <Pencil />
            编辑
          </ToolbarButton>
        </PopoverTrigger>
        <PopoverContent
          aria-label="快速编辑控件"
          :reference="anchor ?? undefined"
          :side="placement === 'top' ? 'bottom' : 'top'"
          :side-offset="12"
          :collision-boundary="stage"
          :collision-padding="8"
          prioritize-position
          sticky="always"
          class="w-72 max-w-(--reka-popover-content-available-width) p-3"
          @open-auto-focus.prevent="($event.target as HTMLElement).querySelector('input')?.select()"
        >
          <CanvasQuickEdit
            :item="item"
            :page-width="pageWidth"
            :page-height="pageHeight"
            :is-field="isField"
            @update="emit('update', $event)"
            @done="editing = false"
          />
        </PopoverContent>
      </Popover>
      <template v-if="item.kind === 'LABEL'">
        <ToolbarButton
          :class="iconButton"
          title="加粗"
          aria-label="加粗"
          :aria-pressed="!!item.bold"
          @click="emit('update', { bold: !item.bold })"
        >
          <Bold />
        </ToolbarButton>
        <ToolbarButton
          v-for="align in alignments"
          :key="align.value"
          :class="iconButton"
          :title="align.label"
          :aria-label="align.label"
          :aria-pressed="(item.align ?? 'LEFT') === align.value"
          @click="emit('update', { align: align.value })"
        >
          <component :is="align.icon" />
        </ToolbarButton>
      </template>
      <template v-else-if="isField">
        <ToolbarButton
          v-for="flag in flags"
          :key="flag.key"
          :class="cn(iconButton, 'w-auto px-2')"
          :aria-pressed="item[flag.key]"
          @click="emit('update', { [flag.key]: !item[flag.key] })"
        >
          {{ flag.label }}
        </ToolbarButton>
      </template>
      <ToolbarSeparator class="mx-1 h-4 w-px bg-border" />
      <ToolbarButton
        :class="iconButton"
        aria-label="复制控件"
        title="复制控件"
        @click="emit('duplicate')"
      >
        <Copy />
      </ToolbarButton>
      <ToolbarButton
        :class="iconButton"
        :aria-label="favorited ? '取消收藏' : '收藏'"
        :aria-pressed="favorited"
        :title="favorited ? '取消收藏' : '收藏（所有项目可用）'"
        @click="emit('toggleFavorite')"
      >
        <Star :class="{ 'fill-current': favorited }" />
      </ToolbarButton>
      <ToolbarButton
        :class="cn(iconButton, 'text-destructive hover:bg-destructive/10 hover:text-destructive')"
        aria-label="删除控件"
        title="删除控件"
        @click="emit('remove')"
      >
        <Trash2 />
      </ToolbarButton>
    </ToolbarRoot>
  </div>
</template>
