<script setup lang="ts">
import { FolderPlus, X } from "@lucide/vue";
import { nextTick, ref, useTemplateRef, watch } from "vue";
import { Button } from "@/components/ui/button";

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

const dialogRef = useTemplateRef<HTMLDialogElement>("dialogRef");
const nameInputRef = useTemplateRef<HTMLInputElement>("nameInputRef");
const name = ref("");
const description = ref("");
const errorMsg = ref("");

watch(
  () => props.open,
  async (isOpen) => {
    const el = dialogRef.value;
    if (!el) return;
    if (isOpen) {
      name.value = props.initialName ?? "";
      description.value = props.initialDescription ?? "";
      errorMsg.value = "";
      if (!el.open) {
        el.showModal();
      }
      await nextTick();
      nameInputRef.value?.focus();
    } else if (el.open) {
      el.close();
    }
  },
);

function handleClose() {
  const el = dialogRef.value;
  if (el) el.returnValue = "";
  emit("close");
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
  <dialog
    ref="dialogRef"
    aria-labelledby="folder-dialog-title"
    class="composer-dialog m-auto w-[min(26rem,calc(100%-2rem))] rounded-xl border border-foreground/[0.08] bg-card p-0 text-card-foreground apple-overlay-shadow"
    @close="handleClose"
  >
    <form class="flex flex-col gap-5 p-6" novalidate @submit.prevent="handleSubmit">
      <div class="flex items-start justify-between gap-3">
        <div class="flex items-center gap-2.5">
          <div
            class="flex size-9 items-center justify-center rounded-lg bg-primary/10 text-primary"
          >
            <FolderPlus class="size-4.5" />
          </div>
          <div>
            <h1 id="folder-dialog-title" class="text-[17px] font-semibold tracking-[-0.018em]">
              {{ mode === "create" ? "新建项目文件夹" : "重命名项目文件夹" }}
            </h1>
            <p class="text-[12px] text-muted-foreground">
              用于归类保存在浏览器 IndexedDB 的控件模板
            </p>
          </div>
        </div>
        <button
          type="button"
          class="flex size-7 items-center justify-center rounded-md text-muted-foreground hover:bg-accent hover:text-foreground"
          aria-label="关闭弹窗"
          @click="dialogRef?.close()"
        >
          <X class="size-4" />
        </button>
      </div>

      <div class="space-y-4">
        <div class="space-y-1.5">
          <label for="composer-folder-name" class="block text-[13px] font-medium text-foreground">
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
            class="h-9 w-full rounded-sm border border-input bg-background px-3 text-[14px] text-foreground placeholder:text-muted-foreground focus-visible:outline-2 focus-visible:outline-ring"
            @input="errorMsg = ''"
          />
          <p
            v-if="errorMsg"
            id="composer-folder-error"
            role="status"
            aria-live="polite"
            class="text-[12px] text-destructive"
          >
            {{ errorMsg }}
          </p>
        </div>

        <div class="space-y-1.5">
          <label for="composer-folder-desc" class="block text-[13px] font-medium text-foreground">
            备注说明（可选）
          </label>
          <input
            id="composer-folder-desc"
            v-model="description"
            type="text"
            name="folderDescription"
            maxlength="120"
            placeholder="记录该项目的适用业务场景"
            class="h-9 w-full rounded-sm border border-input bg-background px-3 text-[14px] text-foreground placeholder:text-muted-foreground focus-visible:outline-2 focus-visible:outline-ring"
          />
        </div>
      </div>

      <div class="flex justify-end gap-2 pt-1">
        <Button type="button" variant="outline" size="sm" @click="dialogRef?.close()">取消</Button>
        <Button type="submit" variant="default" size="sm">
          {{ mode === "create" ? "创建文件夹" : "保存修改" }}
        </Button>
      </div>
    </form>
  </dialog>
</template>

<style scoped>
.composer-dialog:modal {
  overscroll-behavior: contain;
}

.composer-dialog::backdrop {
  background-color: rgb(0 0 0 / 40%);
  backdrop-filter: blur(4px);
  overflow: hidden;
  overscroll-behavior: contain;
}
</style>
