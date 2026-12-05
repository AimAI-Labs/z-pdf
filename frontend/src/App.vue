<script setup lang="ts">
import { RouterView } from "vue-router";
import ThemeToggle from "@/components/ThemeToggle.vue";
import { Toaster } from "@/components/ui/toast";
</script>

<template>
  <div
    class="h-dvh w-full overflow-hidden bg-background text-foreground max-[960px]:h-auto max-[960px]:min-h-dvh max-[960px]:overflow-visible"
  >
    <RouterView />
    <Toaster />
    <div class="fixed right-4 bottom-4 z-40 sm:right-5 sm:bottom-5">
      <ThemeToggle />
    </div>
  </div>
</template>
