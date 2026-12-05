<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cva } from "class-variance-authority";
import { cn } from "@/lib/utils";

const badgeVariants = cva(
  "inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-[12px] font-normal tracking-[-0.01em] transition-colors duration-150",
  {
    variants: {
      tone: {
        neutral: "border-foreground/[0.08] bg-card text-apple-ink-80",
        ok: "border-emerald-600/20 bg-emerald-50/90 text-emerald-800 dark:border-emerald-400/30 dark:bg-emerald-500/12 dark:text-emerald-200",
        warn: "border-amber-600/25 bg-amber-50/90 text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-200",
      },
    },
    defaultVariants: {
      tone: "neutral",
    },
  },
);

const dotVariants = cva("size-1.5 rounded-full shrink-0", {
  variants: {
    tone: {
      neutral: "bg-muted-foreground/70",
      ok: "bg-emerald-600",
      warn: "bg-amber-600",
    },
  },
  defaultVariants: {
    tone: "neutral",
  },
});

const props = defineProps<{
  tone?: "ok" | "warn" | "neutral";
  class?: HTMLAttributes["class"];
}>();
</script>

<template>
  <span
    :class="cn(badgeVariants({ tone: props.tone }), props.class)"
    :data-tone="tone ?? 'neutral'"
  >
    <span :class="dotVariants({ tone: props.tone })" aria-hidden="true" />
    <slot />
  </span>
</template>
