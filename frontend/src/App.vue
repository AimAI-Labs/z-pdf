<script setup lang="ts">
import { RouterView } from "vue-router";
import { Toaster } from "@/components/ui/toast";
</script>

<template>
  <div class="min-h-screen bg-background text-foreground">
    <main class="mx-auto w-full max-w-[94rem] p-5 sm:p-6">
      <RouterView />
    </main>
    <Toaster />
  </div>
</template>
