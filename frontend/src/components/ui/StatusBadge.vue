<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cva } from "class-variance-authority";
import { cn } from "@/lib/utils";

const badgeVariants = cva(
  "inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium transition-colors duration-150",
  {
    variants: {
      tone: {
        neutral: "border-border bg-secondary text-secondary-foreground",
        ok: "border-emerald-200 bg-emerald-50 text-emerald-700",
        warn: "border-amber-200 bg-amber-50 text-amber-800",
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
      ok: "bg-emerald-500",
      warn: "bg-amber-500",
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
