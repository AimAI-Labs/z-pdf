<script setup lang="ts">
import { CircleAlert, CircleCheck, Info, TriangleAlert, X } from "@lucide/vue";
import { cva } from "class-variance-authority";
import {
  ToastClose,
  ToastDescription,
  ToastRoot,
  ToastTitle,
  ToastViewport,
  useToastManager,
} from "reka-ui";
import { cn } from "@/lib/utils";
import type { ToastTone } from ".";

const { toasts } = useToastManager();

const toastVariants = cva(
  [
    "apple-overlay-shadow group pointer-events-auto relative flex w-full items-start gap-2.5 overflow-hidden rounded-[14px] border px-4 py-3 pr-9",
    "transition-[transform,opacity] duration-150",
    "data-[state=open]:animate-in data-[state=open]:fade-in-0 data-[state=open]:slide-in-from-top-2 data-[state=open]:zoom-in-95 data-[state=open]:duration-200",
    "data-[state=closed]:animate-out data-[state=closed]:fade-out-0 data-[state=closed]:slide-out-to-right-full data-[state=closed]:duration-150",
    "data-[swipe=move]:translate-x-(--reka-toast-swipe-move-x) data-[swipe=move]:transition-none",
    "data-[swipe=cancel]:translate-x-0 data-[swipe=cancel]:transition-transform",
    "data-[swipe=end]:animate-out data-[swipe=end]:fade-out-0 data-[swipe=end]:slide-out-to-right-full",
  ].join(" "),
  {
    variants: {
      tone: {
        default: "apple-frosted-white border-foreground/[0.08] text-card-foreground",
        info: "border-primary/25 bg-blue-100 text-blue-900 dark:border-blue-400/30 dark:bg-blue-500/15 dark:text-blue-100",
        success:
          "border-emerald-600/25 bg-emerald-100 text-emerald-900 dark:border-emerald-400/30 dark:bg-emerald-500/15 dark:text-emerald-100",
        warning:
          "border-amber-600/30 bg-amber-100 text-amber-900 dark:border-amber-400/35 dark:bg-amber-500/15 dark:text-amber-100",
        error:
          "border-destructive/30 bg-red-100 text-red-900 dark:border-red-400/35 dark:bg-red-500/15 dark:text-red-100",
      },
    },
    defaultVariants: {
      tone: "default",
    },
  },
);

function resolveTone(status: string | undefined): ToastTone {
  if (
    status === "success" ||
    status === "error" ||
    status === "warning" ||
    status === "info" ||
    status === "default"
  ) {
    return status;
  }
  return "default";
}
</script>

<template>
  <ToastRoot
    v-for="item in toasts"
    :key="item.id"
    :toast="item"
    :class="cn(toastVariants({ tone: resolveTone(item.status) }))"
  >
    <CircleCheck
      v-if="item.status === 'success'"
      class="mt-0.5 size-4 shrink-0"
      aria-hidden="true"
    />
    <CircleAlert
      v-else-if="item.status === 'error'"
      class="mt-0.5 size-4 shrink-0"
      aria-hidden="true"
    />
    <TriangleAlert
      v-else-if="item.status === 'warning'"
      class="mt-0.5 size-4 shrink-0"
      aria-hidden="true"
    />
    <Info v-else class="mt-0.5 size-4 shrink-0" aria-hidden="true" />

    <div class="grid min-w-0 flex-1 gap-0.5">
      <ToastTitle v-if="item.title" class="text-[13px] font-semibold leading-snug">
        {{ item.title }}
      </ToastTitle>
      <ToastDescription v-if="item.description" class="text-[13px] leading-snug break-words">
        {{ item.description }}
      </ToastDescription>
    </div>

    <ToastClose
      aria-label="关闭通知"
      class="absolute top-2.5 right-2.5 inline-flex size-6 items-center justify-center rounded-full transition-colors duration-150 hover:bg-foreground/[0.06] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring"
    >
      <X class="size-3.5" />
    </ToastClose>
  </ToastRoot>

  <ToastViewport
    class="fixed top-14 left-1/2 z-60 flex w-full max-w-[min(25rem,calc(100%-2rem))] -translate-x-1/2 flex-col gap-2 p-0 outline-none max-[961px]:top-[max(4rem,env(safe-area-inset-top))] max-[961px]:max-h-[32dvh] max-[961px]:overflow-y-auto max-[961px]:[&>li]:shrink-0"
  />
</template>
