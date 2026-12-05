<script setup lang="ts">
import { ArrowLeftRight, FileText } from "@lucide/vue";
import { RouterLink, RouterView } from "vue-router";
import { Toaster } from "@/components/ui/toast";
</script>

<template>
  <div class="min-h-screen flex flex-col bg-background text-foreground">
    <nav
      class="sticky top-0 z-30 flex items-center justify-between gap-4 border-b border-border/80 bg-card/85 px-6 py-3 backdrop-blur-md"
      aria-label="主导航"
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
      <div class="flex items-center gap-1 rounded-lg bg-muted/70 p-1">
        <RouterLink
          to="/"
          class="inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-sm font-medium text-muted-foreground no-underline transition-[color,background-color,box-shadow] duration-150 hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring/60"
          active-class="bg-card text-foreground shadow-xs ring-1 ring-slate-950/5"
        >
          <FileText class="size-3.5" />
          文档工作台
        </RouterLink>
        <RouterLink
          to="/tools/base64"
          class="inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-sm font-medium text-muted-foreground no-underline transition-[color,background-color,box-shadow] duration-150 hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring/60"
          active-class="bg-card text-foreground shadow-xs ring-1 ring-slate-950/5"
        >
          <ArrowLeftRight class="size-3.5" />
          本地 Base64 工具
        </RouterLink>
      </div>
    </nav>
    <main class="mx-auto w-full max-w-[94rem] flex-1 p-5 sm:p-6">
      <RouterView v-slot="{ Component }">
        <Transition name="view-fade" mode="out-in">
          <component :is="Component" />
        </Transition>
      </RouterView>
    </main>
    <Toaster />
  </div>
</template>
