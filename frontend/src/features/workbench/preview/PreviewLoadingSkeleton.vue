<template>
  <div class="flex flex-col items-center gap-4 px-2 py-4" role="status" aria-label="正在加载 PDF">
    <div
      class="apple-product-shadow flex aspect-[1/1.414] w-full max-w-[680px] flex-col justify-between rounded-[2px] bg-card p-8 ring-1 ring-foreground/[0.06] sm:p-10"
      aria-hidden="true"
    >
      <div class="space-y-6">
        <div class="space-y-2.5">
          <div class="h-6 w-2/5 rounded bg-foreground/[0.08] motion-safe:animate-pulse" />
          <div class="h-3.5 w-1/4 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
        </div>
        <div class="h-px w-full bg-foreground/[0.06]" />
        <div class="space-y-2.5">
          <div class="h-3 w-full rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
          <div class="h-3 w-[94%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
          <div class="h-3 w-[86%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
          <div class="h-3 w-[68%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
        </div>
        <div class="grid grid-cols-3 gap-3 pt-2">
          <div class="h-16 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
          <div class="h-16 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
          <div class="h-16 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
        </div>
        <div class="space-y-2.5 pt-2">
          <div class="h-3 w-[92%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
          <div class="h-3 w-full rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
          <div class="h-3 w-[78%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
        </div>
      </div>
      <div class="flex items-center justify-between pt-6">
        <div class="h-2.5 w-20 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
        <div class="h-2.5 w-12 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
      </div>
    </div>
    <span class="text-[12px] text-muted-foreground">正在加载 PDF…</span>
  </div>
</template>
