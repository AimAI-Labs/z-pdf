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
    "apple-frosted-white apple-overlay-shadow group pointer-events-auto relative flex w-full items-start gap-2.5 overflow-hidden rounded-[14px] border px-4 py-3 pr-9 text-card-foreground",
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
        default: "border-black/[0.08]",
        info: "border-primary/20",
        success: "border-emerald-600/20",
        warning: "border-amber-600/25",
        error: "border-destructive/25",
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
      class="mt-0.5 size-4 shrink-0 text-emerald-600"
      aria-hidden="true"
    />
    <CircleAlert
      v-else-if="item.status === 'error'"
      class="mt-0.5 size-4 shrink-0 text-destructive"
      aria-hidden="true"
    />
    <TriangleAlert
      v-else-if="item.status === 'warning'"
      class="mt-0.5 size-4 shrink-0 text-amber-600"
      aria-hidden="true"
    />
    <Info v-else class="mt-0.5 size-4 shrink-0 text-primary" aria-hidden="true" />

    <div class="grid min-w-0 flex-1 gap-0.5">
      <ToastTitle v-if="item.title" class="text-[13px] font-semibold leading-snug text-foreground">
        {{ item.title }}
      </ToastTitle>
      <ToastDescription
        v-if="item.description"
        class="text-[13px] leading-snug break-words"
        :class="item.title ? 'text-muted-foreground' : 'text-foreground'"
      >
        {{ item.description }}
      </ToastDescription>
    </div>

    <ToastClose
      aria-label="关闭通知"
      class="absolute top-2.5 right-2.5 inline-flex size-6 items-center justify-center rounded-full text-muted-foreground transition-colors duration-150 hover:bg-black/[0.06] hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring"
    >
      <X class="size-3.5" />
    </ToastClose>
  </ToastRoot>

  <ToastViewport
    class="fixed top-14 left-1/2 z-60 flex w-full max-w-[min(25rem,calc(100vw-2rem))] -translate-x-1/2 flex-col gap-2 p-0 outline-none"
  />
</template>
