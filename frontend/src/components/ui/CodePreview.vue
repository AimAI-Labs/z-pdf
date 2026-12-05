<script setup lang="ts">
import { PanelRightOpen, X } from "@lucide/vue";
import {
  DialogClose,
  DialogContent,
  DialogOverlay,
  DialogPortal,
  DialogRoot,
  DialogTitle,
  DialogTrigger,
} from "reka-ui";
import { useTemplateRef } from "vue";
import { Button } from "@/components/ui/button";
import CodeViewer from "./CodeViewer.vue";

defineProps<{
  text: string;
  title: string;
  language: "xml" | "plaintext";
  lineNumbers?: readonly number[];
  drawerOnly?: boolean;
}>();

const drawerBody = useTemplateRef<HTMLDivElement>("drawerBody");
</script>

<template>
  <DialogRoot>
    <DialogTrigger as-child>
      <Button
        type="button"
        size="xs"
        variant="outline"
        class="shrink-0"
        :aria-label="`展开查看${title}`"
      >
        <PanelRightOpen class="size-3.5" />
        展开查看
      </Button>
    </DialogTrigger>
    <DialogPortal>
      <DialogOverlay
        class="fixed inset-0 z-50 bg-black/40 motion-safe:data-[state=open]:animate-in motion-safe:data-[state=closed]:animate-out motion-safe:fade-in-0 motion-safe:fade-out-0 motion-safe:duration-200"
      />
      <DialogContent
        :aria-describedby="undefined"
        class="fixed inset-y-0 right-0 z-50 flex w-full flex-col gap-3 border-l border-border bg-card p-4 shadow-2xl outline-none sm:w-[min(80vw,90rem)] motion-safe:data-[state=open]:animate-in motion-safe:data-[state=closed]:animate-out motion-safe:slide-in-from-right-full motion-safe:slide-out-to-right-full motion-safe:duration-200"
      >
        <div class="flex shrink-0 items-center justify-between gap-3">
          <DialogTitle class="min-w-0 truncate text-base font-semibold">{{ title }}</DialogTitle>
          <DialogClose as-child>
            <Button type="button" variant="ghost" size="icon" aria-label="关闭文本抽屉">
              <X class="size-4" />
            </Button>
          </DialogClose>
        </div>
        <div ref="drawerBody" class="flex min-h-0 min-w-0 flex-1 flex-col" />
      </DialogContent>
    </DialogPortal>

    <Teleport :to="drawerBody ?? 'body'" :disabled="!drawerBody">
      <CodeViewer
        v-if="!drawerOnly || drawerBody"
        :text="text"
        :title="title"
        :language="language"
        :line-numbers="lineNumbers"
      >
        <slot />
      </CodeViewer>
    </Teleport>
  </DialogRoot>
</template>
