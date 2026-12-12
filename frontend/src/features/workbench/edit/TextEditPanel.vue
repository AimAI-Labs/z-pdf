<script setup lang="ts">
import { Eraser, FileDown, MousePointerClick, Move } from "@lucide/vue";
import { computed } from "vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import type { TextEditing } from "./useTextEditing";

const props = defineProps<{
  editing: TextEditing;
  page: number;
  pageCount: number;
  busy: boolean;
  inspecting: boolean;
  writeEnabled: boolean;
  hasSignature: boolean;
}>();

const emit = defineEmits<{
  apply: [];
  clear: [];
  "goto-page": [page: number];
}>();

const currentBlocks = computed(() => props.editing.blocks.get(props.page - 1)?.length ?? 0);

const changes = computed(() =>
  [...props.editing.drafts.values()].map((draft) => ({
    key: draft.blockKey,
    page: draft.pageIndex + 1,
    original: draft.original,
    text: draft.text,
    removed: draft.removed,
    moved: draft.dx !== 0 || draft.dy !== 0,
    dx: Math.round(draft.dx * 10) / 10,
    dy: Math.round(draft.dy * 10) / 10,
  })),
);

const submitBlockedReason = computed(() => {
  if (props.hasSignature) return "已签名的 PDF 无法改写文本（签名会失效）。";
  if (!props.writeEnabled) return "当前部署未开启写入能力，无法导出编辑后的 PDF。";
  return "";
});

const pageEmptyNotice = computed(() => {
  if (submitBlockedReason.value) return "";
  if (currentBlocks.value === 0) return "当前页没有可编辑的文本层（可能是扫描件或动态 XFA 页面）。";
  return "";
});

function revert(key: string) {
  props.editing.restoreByKey(key);
}
</script>

<template>
  <div class="flex h-full min-h-0 flex-col gap-3.5">
    <InfoNotice
      tone="info"
      title="页面文本编辑"
      description="双击页面文字改字，拖动改变位置，选中后按 Delete 删除。应用后生成新 PDF。增量历史或矩形覆盖下可能保留原文，请勿用于敏感信息脱敏。"
    />

    <div class="flex flex-wrap items-center gap-2">
      <StatusBadge tone="neutral">本页 {{ currentBlocks }} 段可选</StatusBadge>
      <StatusBadge :tone="editing.dirty.value ? 'warn' : 'ok'">
        {{ editing.dirty.value ? `已改动 ${editing.changeCount.value} 处` : "暂无改动" }}
      </StatusBadge>
      <StatusBadge v-if="pageCount > 1" tone="neutral">共 {{ pageCount }} 页</StatusBadge>
    </div>

    <div
      class="flex shrink-0 flex-wrap items-center gap-2 border-y border-foreground/[0.06] py-2.5"
    >
      <Button
        type="button"
        variant="default"
        size="sm"
        :disabled="busy || inspecting || !editing.dirty.value || Boolean(submitBlockedReason)"
        @click="emit('apply')"
      >
        <FileDown class="size-3.5" />
        {{ busy ? "正在生成…" : "应用并导出新 PDF" }}
      </Button>
      <Button
        type="button"
        variant="outline"
        size="sm"
        :disabled="busy || !editing.dirty.value"
        @click="emit('clear')"
      >
        <Eraser class="size-3.5" />
        清除改动
      </Button>
    </div>

    <p v-if="submitBlockedReason" class="text-[12px] leading-relaxed text-muted-foreground">
      {{ submitBlockedReason }}
    </p>
    <p v-else-if="pageEmptyNotice" class="text-[12px] leading-relaxed text-muted-foreground">
      {{ pageEmptyNotice }}
    </p>

    <div v-else class="flex items-center gap-1.5 text-[12px] text-muted-foreground">
      <MousePointerClick class="size-3.5 shrink-0" />
      <span>双击改字 · 拖动移位 · Delete 删除</span>
    </div>

    <p
      v-if="editing.lastWarning.value"
      class="text-[12px] leading-relaxed text-amber-700"
      role="status"
    >
      {{ editing.lastWarning.value }}
    </p>

    <ol v-if="changes.length" class="flex min-h-0 flex-1 flex-col gap-2 overflow-auto pr-1 pb-1">
      <li
        v-for="change in changes"
        :key="change.key"
        class="rounded-md border px-3 py-2"
        :class="
          editing.errorKey.value === change.key
            ? 'border-red-500/70 bg-red-500/[0.06]'
            : 'border-foreground/[0.08] bg-background/60'
        "
      >
        <div class="flex items-start justify-between gap-2">
          <div class="min-w-0 flex-1">
            <div class="flex flex-wrap items-center gap-1.5 text-[11px] text-muted-foreground">
              <button
                type="button"
                class="underline-offset-2 hover:underline"
                @click="emit('goto-page', change.page)"
              >
                第 {{ change.page }} 页
              </button>
              <span v-if="change.removed" class="text-red-600">已删除</span>
              <span v-else-if="change.moved" class="flex items-center gap-1 text-amber-700">
                <Move class="size-3" />
                {{ change.dx }} / {{ change.dy }} pt
              </span>
              <span v-if="editing.errorKey.value === change.key" class="font-medium text-red-600">
                匹配冲突，请撤销或缩小范围
              </span>
            </div>
            <p class="mt-0.5 truncate text-[12px] text-foreground" :title="change.original">
              {{ change.original }}
            </p>
            <p
              v-if="!change.removed && change.text !== change.original"
              class="mt-0.5 truncate text-[12px] font-medium text-amber-700"
              :title="change.text"
            >
              {{ change.text }}
            </p>
          </div>
          <Button
            type="button"
            variant="ghost"
            size="sm"
            :disabled="busy || inspecting"
            @click="revert(change.key)"
            >撤销</Button
          >
        </div>
      </li>
    </ol>
  </div>
</template>
