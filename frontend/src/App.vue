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
    <div class="fixed top-3 right-3 z-40 sm:top-4 sm:right-4">
      <ThemeToggle />
    </div>
  </div>
</template>
