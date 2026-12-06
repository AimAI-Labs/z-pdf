<script setup lang="ts">
import ThemeToggle from "@/components/ThemeToggle.vue";
</script>

<template>
  <header
    class="apple-frosted relative flex shrink-0 flex-wrap items-center justify-between gap-2.5 border-b border-foreground/[0.08] py-2.5 pr-14 pl-4 sm:pr-16 sm:pl-5"
  >
    <div class="flex min-w-0 flex-wrap items-center gap-2.5">
      <slot name="left" />
    </div>

    <div class="flex flex-wrap items-center gap-2">
      <slot name="right" />
    </div>

    <div class="absolute top-2.5 right-4 sm:right-5">
      <ThemeToggle />
    </div>
  </header>
</template>
