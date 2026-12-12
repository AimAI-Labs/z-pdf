<script setup lang="ts">
import { RouterView } from "vue-router";
import { Toaster } from "@/components/ui/toast";
</script>

<template>
  <div
    class="h-dvh w-full overflow-hidden bg-background text-foreground max-lg:h-auto max-lg:min-h-dvh max-lg:overflow-visible"
  >
    <RouterView />
    <Toaster />
  </div>
</template>
