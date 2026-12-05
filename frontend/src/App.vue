<script setup lang="ts">
import { FileText } from "@lucide/vue";
import { RouterView } from "vue-router";
import { Toaster } from "@/components/ui/toast";
</script>

<template>
  <div class="min-h-screen flex flex-col bg-background text-foreground">
    <header
      class="sticky top-0 z-30 flex items-center justify-between gap-4 border-b border-border/80 bg-card/85 px-6 py-3 backdrop-blur-md"
    >
      <div class="flex items-center gap-2.5">
        <span
          class="inline-flex size-7 items-center justify-center rounded-lg bg-primary text-primary-foreground shadow-xs"
          aria-hidden="true"
        >
          <FileText class="size-4" />
        </span>
        <span class="text-sm font-semibold tracking-tight text-foreground">ZPDF Workbench</span>
      </div>
      <span class="text-xs text-muted-foreground">浏览器离线预览 · 无服务端文件存储</span>
    </header>
    <main class="mx-auto w-full max-w-[94rem] flex-1 p-5 sm:p-6">
      <RouterView />
    </main>
    <Toaster />
  </div>
</template>
