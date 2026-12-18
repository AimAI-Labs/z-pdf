<script setup lang="ts">
import { FolderPlus } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";
import { FIELD_CLASS, FIELD_LABEL_CLASS } from "../composerUi";
import type { ProjectFolder } from "../types";
import ComposerSelect from "./ComposerSelect.vue";

const selectedFolderId = defineModel<string>("selectedFolderId", { required: true });

const props = defineProps<{
  folders: readonly ProjectFolder[];
}>();

const emit = defineEmits<{
  "create-folder": [name: string];
}>();

const folderOptions = computed(() =>
  props.folders.map((folder) => ({ value: folder.id, label: folder.name })),
);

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
  <div class="space-y-2.5 border-b border-foreground/[0.06] bg-background/70 px-5 py-3">
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="flex min-w-0 flex-1 items-center gap-2 max-sm:basis-full">
        <label for="import-target-folder" :class="[FIELD_LABEL_CLASS, 'shrink-0']">
          保存至项目文件夹
        </label>
        <ComposerSelect
          id="import-target-folder"
          v-model="selectedFolderId"
          :options="folderOptions"
          placeholder="选择项目文件夹"
          class="min-w-0 max-w-xs flex-1"
        />
      </div>
      <Button
        type="button"
        variant="outline"
        size="xs"
        @click="creatingInlineFolder = !creatingInlineFolder"
      >
        <FolderPlus class="size-3" />
        新建文件夹
      </Button>
    </div>

    <div v-if="creatingInlineFolder" class="flex flex-wrap items-center gap-1.5 pt-0.5">
      <input
        v-model="inlineFolderName"
        type="text"
        maxlength="48"
        placeholder="输入新项目文件夹名称"
        :class="cn(FIELD_CLASS, 'min-w-[13rem] flex-1')"
        @keydown.enter.prevent="submitInlineFolder"
      />
      <Button type="button" variant="default" size="xs" @click="submitInlineFolder">
        确认创建
      </Button>
      <Button type="button" variant="outline" size="xs" @click="creatingInlineFolder = false">
        取消
      </Button>
      <span v-if="inlineError" class="text-[11px] text-destructive">{{ inlineError }}</span>
    </div>
  </div>
</template>
