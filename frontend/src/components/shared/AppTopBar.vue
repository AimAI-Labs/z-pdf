<script setup lang="ts">
import ThemeToggle from "@/components/ThemeToggle.vue";
</script>

<template>
  <header
    class="apple-frosted flex shrink-0 items-center gap-2.5 border-b border-foreground/[0.08] px-4 py-2.5 sm:px-5"
  >
    <div class="flex min-w-0 flex-1 flex-wrap items-center justify-between gap-2.5">
      <div class="flex min-w-0 flex-1 items-center gap-2.5 overflow-hidden">
        <slot name="left" />
      </div>

      <div v-if="$slots.right" class="flex shrink-0 items-center gap-2">
        <slot name="right" />
      </div>
    </div>

    <ThemeToggle />
  </header>
</template>
