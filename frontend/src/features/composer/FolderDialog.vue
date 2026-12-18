<script setup lang="ts">
import { FolderPlus, X } from "@lucide/vue";
import { nextTick, ref, useTemplateRef, watch } from "vue";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import { FIELD_CLASS, FIELD_LABEL_CLASS } from "./composerUi";

const props = defineProps<{
  open: boolean;
  mode: "create" | "rename";
  initialName?: string;
  initialDescription?: string;
}>();

const emit = defineEmits<{
  close: [];
  submit: [payload: { name: string; description: string }];
}>();

const nameInputRef = useTemplateRef<HTMLInputElement>("nameInputRef");
const name = ref("");
const description = ref("");
const errorMsg = ref("");

watch(
  () => props.open,
  async (isOpen) => {
    if (isOpen) {
      name.value = props.initialName ?? "";
      description.value = props.initialDescription ?? "";
      errorMsg.value = "";
      await nextTick();
      nameInputRef.value?.focus();
    }
  },
);

function handleOpenChange(open: boolean) {
  if (!open) {
    emit("close");
  }
}

function handleSubmit() {
  const trimmed = name.value.trim();
  if (!trimmed) {
    errorMsg.value = "请输入项目文件夹名称。";
    nameInputRef.value?.focus();
    return;
  }
  if (trimmed.length > 48) {
    errorMsg.value = "文件夹名称不能超过 48 个字符。";
    nameInputRef.value?.focus();
    return;
  }
  errorMsg.value = "";
  emit("submit", {
    name: trimmed,
    description: description.value.trim(),
  });
}
</script>

<template>
  <Dialog :open="open" @update:open="handleOpenChange">
    <DialogContent
      class="max-w-[min(26rem,calc(100%-2rem))] p-0"
      @open-auto-focus="
        (event) => {
          event.preventDefault();
          nameInputRef?.focus();
        }
      "
    >
      <form class="flex flex-col overflow-hidden" novalidate @submit.prevent="handleSubmit">
        <div
          class="flex shrink-0 items-start justify-between gap-3 border-b border-foreground/[0.06] px-5 py-3.5"
        >
          <div class="flex min-w-0 items-center gap-2.5">
            <div
              class="flex size-8 shrink-0 items-center justify-center rounded-sm bg-primary/10 text-primary"
            >
              <FolderPlus class="size-4" />
            </div>
            <div class="min-w-0">
              <DialogTitle class="text-[15px] font-semibold tracking-[-0.015em] text-foreground">
                {{ mode === "create" ? "新建项目文件夹" : "重命名项目文件夹" }}
              </DialogTitle>
              <DialogDescription class="mt-0.5 text-[12px] text-muted-foreground">
                用于归类保存在浏览器 IndexedDB 的控件模板
              </DialogDescription>
            </div>
          </div>
          <DialogClose as-child>
            <button
              type="button"
              class="flex size-7 shrink-0 items-center justify-center rounded-sm text-muted-foreground transition-[color,background-color,transform] duration-150 hover:bg-accent hover:text-foreground active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
              aria-label="关闭弹窗"
            >
              <X class="size-4" />
            </button>
          </DialogClose>
        </div>

        <div class="space-y-3 px-5 py-4">
          <div class="space-y-1">
            <label for="composer-folder-name" :class="FIELD_LABEL_CLASS">
              文件夹名称 <span class="text-destructive" aria-hidden="true">*</span>
            </label>
            <input
              id="composer-folder-name"
              ref="nameInputRef"
              v-model="name"
              type="text"
              name="folderName"
              maxlength="48"
              required
              placeholder="例如：报销单常用控件、人事入职模板"
              :aria-invalid="Boolean(errorMsg) || undefined"
              aria-describedby="composer-folder-error"
              :class="FIELD_CLASS"
              @input="errorMsg = ''"
            />
            <p
              v-if="errorMsg"
              id="composer-folder-error"
              role="status"
              aria-live="polite"
              class="text-[11px] text-destructive"
            >
              {{ errorMsg }}
            </p>
          </div>

          <div class="space-y-1">
            <label for="composer-folder-desc" :class="FIELD_LABEL_CLASS"> 备注说明（可选） </label>
            <input
              id="composer-folder-desc"
              v-model="description"
              type="text"
              name="folderDescription"
              maxlength="120"
              placeholder="记录该项目的适用业务场景"
              :class="FIELD_CLASS"
            />
          </div>
        </div>

        <div
          class="flex shrink-0 items-center justify-end gap-2 border-t border-foreground/[0.06] bg-background/50 px-5 py-3"
        >
          <Button type="button" variant="outline" size="sm" @click="emit('close')"> 取消 </Button>
          <Button type="submit" variant="default" size="sm">
            {{ mode === "create" ? "创建文件夹" : "保存修改" }}
          </Button>
        </div>
      </form>
    </DialogContent>
  </Dialog>
</template>
