<template>
  <div
    class="flex h-full min-h-[24rem] flex-col items-center justify-center gap-4 bg-background px-6 py-10 text-center"
    role="status"
    aria-label="正在解析本地 PDF"
  >
    <div
      class="apple-product-shadow flex aspect-[1/1.414] w-full max-w-[320px] flex-col justify-between rounded-[2px] bg-card p-6 ring-1 ring-foreground/[0.06]"
      aria-hidden="true"
    >
      <div class="space-y-4">
        <div class="space-y-2">
          <div class="h-4 w-2/5 rounded bg-foreground/[0.08] motion-safe:animate-pulse" />
          <div class="h-2.5 w-1/4 rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
        </div>
        <div class="h-px w-full bg-foreground/[0.06]" />
        <div class="space-y-2">
          <div class="h-2.5 w-full rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
          <div class="h-2.5 w-[90%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
          <div class="h-2.5 w-[76%] rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
        </div>
        <div class="h-14 rounded bg-foreground/[0.04] motion-safe:animate-pulse" />
      </div>
      <div class="h-2 w-16 self-end rounded bg-foreground/[0.05] motion-safe:animate-pulse" />
    </div>
    <p class="text-[14px] font-normal tracking-[-0.012em] text-muted-foreground">
      正在解析本地 PDF…
    </p>
  </div>
</template>
