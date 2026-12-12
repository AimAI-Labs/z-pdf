<script setup lang="ts">
import { PanelRightOpen, X } from "@lucide/vue";
import type { editor } from "monaco-editor";
import {
  DialogClose,
  DialogContent,
  DialogOverlay,
  DialogPortal,
  DialogRoot,
  DialogTitle,
  DialogTrigger,
  SplitterGroup,
  SplitterPanel,
  SplitterResizeHandle,
} from "reka-ui";
import { useTemplateRef } from "vue";
import { Button } from "@/components/ui/button";
import CodeViewer from "./CodeViewer.vue";

const open = defineModel<boolean>("open", { default: false });

defineProps<{
  text: string;
  title: string;
  language: "xml" | "plaintext";
  lineNumbers?: readonly number[];
  decorations?: readonly editor.IModelDeltaDecoration[];
  revealLine?: number;
  revealToken?: number;
  drawerOnly?: boolean;
}>();

const emit = defineEmits<{
  "mouse-down": [event: editor.IEditorMouseEvent];
}>();

const drawerBody = useTemplateRef<HTMLDivElement>("drawerBody");
</script>

<template>
  <DialogRoot v-model:open="open">
    <div
      v-if="$slots['header-left']"
      class="flex shrink-0 flex-wrap items-center justify-between gap-2"
    >
      <div class="flex min-w-0 flex-wrap items-center gap-1.5">
        <slot name="header-left" />
      </div>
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
    </div>
    <DialogTrigger v-else as-child>
      <Button
        type="button"
        size="xs"
        variant="outline"
        :class="drawerOnly ? 'shrink-0' : 'shrink-0 self-end'"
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
        class="group/drawer pointer-events-none! fixed inset-0 z-50 outline-none motion-safe:data-[state=closed]:animate-out motion-safe:fade-out-0 motion-safe:duration-200"
      >
        <SplitterGroup
          direction="horizontal"
          auto-save-id="zpdf.workbench.codePreviewWidth"
          class="h-full"
        >
          <SplitterPanel :default-size="65" :min-size="5" :max-size="65" class="max-md:hidden" />
          <SplitterResizeHandle
            aria-label="调整文本抽屉宽度"
            class="peer/handle pointer-events-auto relative z-10 -mr-1 w-2 touch-none cursor-col-resize outline-none max-md:hidden"
          />
          <SplitterPanel
            :default-size="35"
            :min-size="35"
            :max-size="95"
            class="relative before:pointer-events-none before:absolute before:inset-y-0 before:left-0 before:z-10 before:w-px before:transition-colors before:duration-150 peer-hover/handle:before:bg-foreground/30 peer-data-[state=drag]/handle:before:bg-foreground/45 motion-safe:group-data-[state=open]/drawer:animate-in motion-safe:group-data-[state=closed]/drawer:animate-out motion-safe:slide-in-from-right-full motion-safe:slide-out-to-right-full motion-safe:duration-200 max-md:flex-[1_1_0%]!"
          >
            <div
              class="pointer-events-auto flex h-full min-w-0 flex-col gap-3 bg-card p-4 shadow-2xl"
            >
              <div class="flex shrink-0 items-center justify-between gap-3">
                <DialogTitle class="min-w-0 truncate text-base font-semibold">{{
                  title
                }}</DialogTitle>
                <DialogClose as-child>
                  <Button type="button" variant="ghost" size="icon" aria-label="关闭文本抽屉">
                    <X class="size-4" />
                  </Button>
                </DialogClose>
              </div>
              <div ref="drawerBody" class="flex min-h-0 min-w-0 flex-1 flex-col" />
            </div>
          </SplitterPanel>
        </SplitterGroup>
      </DialogContent>
    </DialogPortal>

    <Teleport :to="drawerBody ?? 'body'" :disabled="!drawerBody">
      <CodeViewer
        v-if="!drawerOnly || drawerBody"
        :text="text"
        :title="title"
        :language="language"
        :line-numbers="lineNumbers"
        :decorations="decorations"
        :reveal-line="revealLine"
        :reveal-token="revealToken"
        @mouse-down="emit('mouse-down', $event)"
      >
        <slot />
      </CodeViewer>
    </Teleport>
  </DialogRoot>
</template>
