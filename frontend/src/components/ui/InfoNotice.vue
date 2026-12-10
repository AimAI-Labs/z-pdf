<script lang="ts">
export type InfoNoticeTone = "neutral" | "info" | "warn" | "danger";
export type InfoNoticeVariant = "box" | "banner";
</script>

<script setup lang="ts">
import { CircleAlert, Info, TriangleAlert } from "@lucide/vue";
import { cva } from "class-variance-authority";
import { computed, useSlots, type HTMLAttributes } from "vue";
import { cn } from "@/lib/utils";

const noticeVariants = cva("flex items-start gap-2 text-[12px] leading-relaxed", {
  variants: {
    variant: {
      box: "rounded-md border px-3 py-2.5",
      banner: "min-w-0 shrink-0 items-center border-b px-4 py-2",
    },
    tone: {
      neutral: "",
      info: "",
      warn: "",
      danger: "",
    },
    interactive: {
      true: "w-full cursor-pointer text-left transition-colors duration-150 focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring",
      false: "",
    },
  },
  compoundVariants: [
    {
      interactive: true,
      tone: "neutral",
      class: "hover:bg-foreground/[0.04]",
    },
    {
      interactive: true,
      tone: "info",
      class: "hover:bg-primary/[0.08]",
    },
    {
      interactive: true,
      tone: "warn",
      class: "hover:bg-amber-100/80 dark:hover:bg-amber-500/18",
    },
    {
      interactive: true,
      tone: "danger",
      class: "hover:bg-destructive/[0.09]",
    },
    {
      variant: "banner",
      tone: "neutral",
      class: "border-foreground/[0.06] bg-card text-muted-foreground",
    },
    {
      variant: "box",
      tone: "neutral",
      class: "border-foreground/[0.08] bg-background text-muted-foreground",
    },
    {
      variant: "banner",
      tone: "info",
      class: "border-primary/15 bg-primary/[0.04] text-apple-ink-80",
    },
    {
      variant: "box",
      tone: "info",
      class: "border-primary/20 bg-primary/[0.05] text-apple-ink-80",
    },
    {
      variant: "banner",
      tone: "warn",
      class:
        "border-amber-600/20 bg-amber-50/80 text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-200",
    },
    {
      variant: "box",
      tone: "warn",
      class:
        "border-amber-600/25 bg-amber-50/85 text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-200",
    },
    {
      variant: "banner",
      tone: "danger",
      class: "border-destructive/20 bg-destructive/[0.05] text-destructive",
    },
    {
      variant: "box",
      tone: "danger",
      class: "border-destructive/25 bg-destructive/[0.05] text-destructive",
    },
  ],
  defaultVariants: {
    variant: "box",
    tone: "neutral",
    interactive: false,
  },
});

const iconVariants = cva("size-3.5 shrink-0", {
  variants: {
    variant: {
      box: "mt-[2px]",
      banner: "",
    },
    tone: {
      neutral: "text-muted-foreground",
      info: "text-primary",
      warn: "text-amber-700 dark:text-amber-300",
      danger: "text-destructive",
    },
  },
  defaultVariants: {
    variant: "box",
    tone: "neutral",
  },
});

const props = withDefaults(
  defineProps<{
    tone?: InfoNoticeTone;
    variant?: InfoNoticeVariant;
    title?: string;
    description?: string;
    interactive?: boolean;
    class?: HTMLAttributes["class"];
  }>(),
  {
    tone: "neutral",
    variant: "box",
    interactive: false,
  },
);

const resolvedRole = computed(() => (props.tone === "danger" ? "alert" : "status"));
const slots = useSlots();
const hasBody = computed(() => Boolean(props.description) || Boolean(slots.default));
const titleEmphasis = computed(() =>
  props.tone === "neutral" || props.tone === "info" ? "text-foreground" : "",
);
</script>

<template>
  <component
    :is="props.interactive ? 'button' : 'div'"
    :type="props.interactive ? 'button' : undefined"
    :class="
      cn(
        noticeVariants({
          variant: props.variant,
          tone: props.tone,
          interactive: props.interactive,
        }),
        props.class,
      )
    "
    :role="props.interactive ? undefined : resolvedRole"
    :data-tone="props.tone"
    :data-variant="props.variant"
  >
    <CircleAlert
      v-if="props.tone === 'danger'"
      :class="iconVariants({ variant: props.variant, tone: props.tone })"
      aria-hidden="true"
    />
    <TriangleAlert
      v-else-if="props.tone === 'warn'"
      :class="iconVariants({ variant: props.variant, tone: props.tone })"
      aria-hidden="true"
    />
    <Info
      v-else
      :class="iconVariants({ variant: props.variant, tone: props.tone })"
      aria-hidden="true"
    />

    <div
      :class="props.variant === 'banner' ? 'min-w-0 flex-1 truncate' : 'min-w-0 flex-1 break-words'"
    >
      <template v-if="props.variant === 'banner'">
        <span v-if="props.title" :class="['font-medium', titleEmphasis]">
          {{ props.title }}
        </span>
        <span v-if="props.title && hasBody" aria-hidden="true"> · </span>
        <span v-if="props.description">{{ props.description }}</span>
        <slot />
      </template>
      <template v-else>
        <p v-if="props.title" :class="['font-medium', titleEmphasis]">
          {{ props.title }}
        </p>
        <div v-if="hasBody" :class="props.title ? 'mt-0.5' : ''">
          <template v-if="props.description">{{ props.description }}</template>
          <slot />
        </div>
      </template>
    </div>

    <div v-if="slots.trailing" class="ml-auto flex shrink-0 items-center self-center pl-2">
      <slot name="trailing" />
    </div>
  </component>
</template>
