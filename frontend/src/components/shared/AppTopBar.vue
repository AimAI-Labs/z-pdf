<script setup lang="ts">
import ThemeToggle from "@/components/ThemeToggle.vue";
</script>

<template>
  <header
    class="apple-frosted flex shrink-0 items-center gap-1 border-b border-foreground/[0.08] px-2 py-1.5 sm:gap-2.5 sm:px-5 sm:py-2.5 max-[1100px]:[&_:is(button,a)]:min-h-11 max-[1100px]:[&_:is(button,a)]:min-w-11 max-[1100px]:[&_svg]:size-4"
  >
    <div class="flex min-w-0 flex-1 items-center justify-between gap-1 sm:gap-2.5">
      <div class="flex min-w-0 flex-1 items-center gap-1.5 sm:gap-2.5">
        <slot name="left" />
      </div>

      <div v-if="$slots.right" class="flex shrink-0 items-center gap-1 sm:gap-2">
        <slot name="right" />
      </div>
    </div>

    <ThemeToggle />
  </header>
</template>
