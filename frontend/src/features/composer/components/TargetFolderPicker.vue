<script setup lang="ts">
import { FolderPlus } from "@lucide/vue";
import { ref, watch } from "vue";
import { Button } from "@/components/ui/button";
import type { ProjectFolder } from "../types";

const selectedFolderId = defineModel<string>("selectedFolderId", { required: true });

const props = defineProps<{
  folders: readonly ProjectFolder[];
}>();

const emit = defineEmits<{
  "create-folder": [name: string];
}>();

const creatingInlineFolder = ref(false);
const inlineFolderName = ref("");
const inlineError = ref("");
const pendingCreatedName = ref<string | null>(null);

watch(
  () => props.folders,
  (nextFolders) => {
    if (nextFolders.length === 0) return;
    if (pendingCreatedName.value) {
      const created = [...nextFolders]
        .reverse()
        .find((folder) => folder.name === pendingCreatedName.value);
      if (created) {
        selectedFolderId.value = created.id;
        pendingCreatedName.value = null;
        return;
      }
    }
    const exists = nextFolders.some((f) => f.id === selectedFolderId.value);
    if (!exists) {
      selectedFolderId.value = nextFolders[nextFolders.length - 1]?.id ?? "";
    }
  },
  { deep: true },
);

function resetInline() {
  creatingInlineFolder.value = false;
  inlineFolderName.value = "";
  inlineError.value = "";
  pendingCreatedName.value = null;
}

function submitInlineFolder() {
  const trimmed = inlineFolderName.value.trim();
  if (!trimmed) {
    inlineError.value = "请输入新文件夹名称";
    return;
  }
  inlineError.value = "";
  pendingCreatedName.value = trimmed;
  emit("create-folder", trimmed);
  inlineFolderName.value = "";
  creatingInlineFolder.value = false;
}

defineExpose({ resetInline });
</script>

<template>
  <div class="border-b border-border bg-secondary/70 px-6 py-3.5 space-y-2.5">
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="flex items-center gap-2 min-w-0 flex-1 max-sm:basis-full">
        <label for="import-target-folder" class="shrink-0 text-[13px] font-medium text-foreground">
          保存至项目文件夹
        </label>
        <select
          id="import-target-folder"
          v-model="selectedFolderId"
          class="h-8 min-w-0 flex-1 max-w-xs rounded-sm border border-input bg-card px-2.5 text-[13px] text-foreground focus-visible:outline-2 focus-visible:outline-ring"
        >
          <option v-for="folder in folders" :key="folder.id" :value="folder.id">
            {{ folder.name }}
          </option>
        </select>
      </div>
      <Button
        type="button"
        variant="outline"
        size="xs"
        @click="creatingInlineFolder = !creatingInlineFolder"
      >
        <FolderPlus class="size-3.5" />
        新建文件夹
      </Button>
    </div>

    <div v-if="creatingInlineFolder" class="flex flex-wrap items-center gap-2 pt-0.5">
      <input
        v-model="inlineFolderName"
        type="text"
        maxlength="48"
        placeholder="输入新项目文件夹名称"
        class="h-8 min-w-[13rem] flex-1 rounded-sm border border-input bg-card px-2.5 text-[13px] focus-visible:outline-2 focus-visible:outline-ring"
        @keydown.enter.prevent="submitInlineFolder"
      />
      <Button type="button" variant="default" size="xs" @click="submitInlineFolder">
        确认创建
      </Button>
      <Button type="button" variant="ghost" size="xs" @click="creatingInlineFolder = false">
        取消
      </Button>
      <span v-if="inlineError" class="text-[12px] text-destructive">{{ inlineError }}</span>
    </div>
  </div>
</template>
