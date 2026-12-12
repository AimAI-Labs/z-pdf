<script setup lang="ts">
import {
  Check,
  ChevronDown,
  ChevronUp,
  Download,
  Eraser,
  MousePointerClick,
  Move,
  Plus,
  Redo2,
  Replace,
  RotateCcw,
  Search,
  Trash2,
  Undo2,
} from "@lucide/vue";
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from "@/components/ui/collapsible";
import { Switch } from "@/components/ui/switch";
import { Button } from "@/components/ui/button";
import { isDraftModified, MAX_TEXT_EDIT_LENGTH, type TextEditing } from "./useTextEditing";

const props = defineProps<{
  editing: TextEditing;
  page: number;
  pageCount: number;
  pageRotation?: number;
  busy: boolean;
  inspecting: boolean;
  writeEnabled: boolean;
  hasSignature: boolean;
}>();

const emit = defineEmits<{
  apply: [downloadAfter: boolean];
  clear: [];
  "goto-page": [page: number];
}>();

const currentBlocks = computed(() => props.editing.blocks.get(props.page - 1)?.length ?? 0);
const selectedDraft = computed(() => props.editing.selectedDraft.value);
const selectedIsModified = computed(() =>
  selectedDraft.value ? isDraftModified(selectedDraft.value) : false,
);

const searchOpen = ref(false);
const findQuery = ref("");
const replaceValue = ref("");
const scopeAllPages = ref(false);
const caseSensitive = ref(false);
const matchCursor = ref(0);
const replaceStatus = ref("");

const searchMatches = computed(() =>
  props.editing.findMatches(findQuery.value, {
    caseSensitive: caseSensitive.value,
    pageIndex: scopeAllPages.value ? undefined : props.page - 1,
  }),
);

watch([scopeAllPages, findQuery], ([allPages, query]) => {
  replaceStatus.value = "";
  matchCursor.value = 0;
  if (allPages && query.length > 0 && !props.editing.allPagesLoaded.value) {
    void props.editing.ensureAllPagesLoaded();
  }
});

watch(searchMatches, (list) => {
  if (list.length === 0) matchCursor.value = 0;
  else if (matchCursor.value >= list.length) matchCursor.value = list.length - 1;
});

function navigateMatch(delta: number) {
  const list = searchMatches.value;
  if (list.length === 0) return;
  const next = (matchCursor.value + delta + list.length) % list.length;
  matchCursor.value = next;
  const target = list[next];
  if (target) focusChange(target.key, target.pageIndex + 1);
}

function handleReplaceCurrent() {
  const list = searchMatches.value;
  const target = list[matchCursor.value];
  if (!target || !findQuery.value) return;
  const ok = props.editing.replaceInBlock(
    target.key,
    findQuery.value,
    replaceValue.value,
    caseSensitive.value,
  );
  if (ok) {
    replaceStatus.value = "已替换当前项";
    const nextList = searchMatches.value;
    if (nextList.length > 0) {
      const next = nextList[Math.min(matchCursor.value, nextList.length - 1)];
      if (next) focusChange(next.key, next.pageIndex + 1);
    }
  }
}

function handleReplaceAll() {
  if (!findQuery.value) return;
  const count = props.editing.replaceAll(findQuery.value, replaceValue.value, {
    caseSensitive: caseSensitive.value,
    pageIndex: scopeAllPages.value ? undefined : props.page - 1,
  });
  replaceStatus.value = count > 0 ? `已批量替换 ${count} 处` : "没有可替换的匹配项";
}

const changes = computed(() =>
  [...props.editing.drafts.values()].map((draft) => ({
    key: draft.blockKey,
    page: draft.pageIndex + 1,
    original: draft.original,
    text: draft.text,
    isNew: draft.isNew,
    removed: draft.removed,
    moved: draft.dx !== 0 || draft.dy !== 0,
    dx: Math.round(draft.dx * 10) / 10,
    dy: Math.round(draft.dy * 10) / 10,
    fontSize: draft.fontSize,
    fontSizeChanged: !draft.isNew && Math.abs(draft.fontSize - draft.originalFontSize) > 1e-3,
    color: draft.color,
  })),
);

const submitBlockedReason = computed(() => {
  if (props.hasSignature) return "已签名的 PDF 无法改写文本（签名会失效）。";
  if (!props.writeEnabled) return "当前部署未开启写入能力，无法应用编辑后的 PDF。";
  return "";
});

const pageEmptyNotice = computed(() => {
  if (submitBlockedReason.value) return "";
  if (currentBlocks.value === 0)
    return "当前页没有可编辑的文本层，但仍可在空白处点击“插入文本”新增文字。";
  return "";
});

function revert(key: string) {
  props.editing.restoreByKey(key);
}

function focusChange(key: string, targetPage: number) {
  emit("goto-page", targetPage);
  props.editing.focusBlock(key);
}

function handleSelectedTextInput(event: Event) {
  const draft = selectedDraft.value;
  if (!draft) return;
  const target = event.target as HTMLTextAreaElement;
  props.editing.updateTextByKey(draft.blockKey, target.value);
}

function handleOffsetInput(axis: "dx" | "dy", event: Event) {
  const draft = selectedDraft.value;
  if (!draft) return;
  const value = Number.parseFloat((event.target as HTMLInputElement).value);
  if (!Number.isFinite(value)) return;
  props.editing.moveToByKey(
    draft.blockKey,
    axis === "dx" ? value : draft.dx,
    axis === "dy" ? value : draft.dy,
  );
}

function handleFontSizeInput(event: Event) {
  const draft = selectedDraft.value;
  if (!draft) return;
  const value = Number.parseFloat((event.target as HTMLInputElement).value);
  if (!Number.isFinite(value)) return;
  props.editing.updateFontSizeByKey(draft.blockKey, value);
}

function handleColorInput(event: Event) {
  const draft = selectedDraft.value;
  if (!draft) return;
  const value = (event.target as HTMLInputElement).value;
  props.editing.updateColorByKey(draft.blockKey, value);
}

function mapScreenDeltaToPdf(sx: number, sy: number, rotation: number): [number, number] {
  const normalized = ((rotation % 360) + 360) % 360;
  if (normalized === 90) return [-sy, sx];
  if (normalized === 180) return [-sx, -sy];
  if (normalized === 270) return [sy, -sx];
  return [sx, sy];
}

function handleWindowKeydown(event: KeyboardEvent) {
  if (event.isComposing || event.defaultPrevented || props.busy || props.inspecting) return;
  const target = event.target as HTMLElement | null;
  if (target?.closest("input, textarea, select, [contenteditable]")) return;
  if (
    typeof document !== "undefined" &&
    document.querySelector('[role="alertdialog"], [role="dialog"]')
  ) {
    return;
  }

  const mod = event.metaKey || event.ctrlKey;
  if (mod && !event.altKey) {
    const key = event.key.toLowerCase();
    if (key === "z") {
      event.preventDefault();
      if (event.shiftKey) props.editing.redo();
      else props.editing.undo();
      return;
    }
    if (key === "y" && !event.shiftKey) {
      event.preventDefault();
      props.editing.redo();
      return;
    }
  }
  if (mod) return;

  if (event.key === "Escape" && props.editing.insertMode.value) {
    event.preventDefault();
    props.editing.insertMode.value = false;
    return;
  }

  const draft = selectedDraft.value;
  if (!draft) return;

  if (event.key === "Escape") {
    props.editing.select(null);
    return;
  }

  if (event.key === "Delete" || event.key === "Backspace") {
    event.preventDefault();
    props.editing.removeByKey(draft.blockKey);
    return;
  }

  const step = event.shiftKey ? 5 : event.altKey ? 0.2 : 1;
  let sx = 0;
  let sy = 0;
  if (event.key === "ArrowLeft") sx = -step;
  else if (event.key === "ArrowRight") sx = step;
  else if (event.key === "ArrowUp") sy = step;
  else if (event.key === "ArrowDown") sy = -step;
  else return;

  event.preventDefault();
  const [dx, dy] = mapScreenDeltaToPdf(sx, sy, props.pageRotation ?? 0);
  props.editing.moveByByKey(draft.blockKey, dx, dy);
}

onMounted(() => {
  window.addEventListener("keydown", handleWindowKeydown);
});

onBeforeUnmount(() => {
  window.removeEventListener("keydown", handleWindowKeydown);
});
</script>

<template>
  <div class="flex h-full min-h-0 flex-col gap-3">
    <InfoNotice
      tone="info"
      title="页面文本编辑"
      description="双击改字、拖动移位（Shift 锁轴）、支持空白处新增文本及调整字号颜色。增量历史或覆盖模式下可能保留原文，请勿用于敏感信息脱敏。"
    />

    <div class="flex flex-wrap items-center gap-2">
      <StatusBadge tone="neutral">本页 {{ currentBlocks }} 段可选</StatusBadge>
      <StatusBadge :tone="editing.dirty.value ? 'warn' : 'ok'">
        {{ editing.dirty.value ? `已改动 ${editing.changeCount.value} 处` : "暂无改动" }}
      </StatusBadge>
      <StatusBadge v-if="pageCount > 1" tone="neutral">共 {{ pageCount }} 页</StatusBadge>
    </div>

    <div class="flex shrink-0 flex-col gap-2 border-y border-foreground/[0.06] py-2.5">
      <div class="flex flex-wrap items-center gap-1.5">
        <Button
          type="button"
          variant="default"
          size="sm"
          :disabled="busy || inspecting || !editing.dirty.value || Boolean(submitBlockedReason)"
          @click="emit('apply', false)"
        >
          <Check class="size-3.5" />
          {{ busy ? "正在应用…" : "应用改动" }}
        </Button>
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="busy || inspecting || !editing.dirty.value || Boolean(submitBlockedReason)"
          @click="emit('apply', true)"
        >
          <Download class="size-3.5" />
          应用并下载
        </Button>
        <Button
          type="button"
          variant="ghost"
          size="sm"
          :disabled="busy || !editing.dirty.value"
          @click="emit('clear')"
        >
          <Eraser class="size-3.5" />
          清除
        </Button>
      </div>

      <div class="flex items-center justify-between gap-2">
        <div class="flex items-center gap-1">
          <Button
            type="button"
            variant="outline"
            size="icon"
            class="size-7 rounded-sm"
            :disabled="busy || inspecting || !editing.canUndo.value"
            title="撤销 (Ctrl+Z)"
            aria-label="撤销"
            @click="editing.undo()"
          >
            <Undo2 class="size-3.5" />
          </Button>
          <Button
            type="button"
            variant="outline"
            size="icon"
            class="size-7 rounded-sm"
            :disabled="busy || inspecting || !editing.canRedo.value"
            title="重做 (Ctrl+Shift+Z)"
            aria-label="重做"
            @click="editing.redo()"
          >
            <Redo2 class="size-3.5" />
          </Button>
          <Button
            type="button"
            :variant="editing.insertMode.value ? 'default' : 'outline'"
            size="xs"
            :disabled="busy || inspecting"
            :aria-pressed="editing.insertMode.value"
            @click="editing.insertMode.value = !editing.insertMode.value"
          >
            <Plus class="size-3" />
            插入文本
          </Button>
        </div>

        <label class="flex cursor-pointer items-center gap-2 text-[11px] text-muted-foreground">
          <span>显示全部文本框</span>
          <Switch
            :model-value="editing.showAllBoxes.value"
            aria-label="显示全部文本框"
            @update:model-value="editing.showAllBoxes.value = $event"
          />
        </label>
      </div>
    </div>

    <p v-if="editing.insertMode.value" class="text-[12px] font-medium text-primary" role="status">
      点击页面任意位置插入文本，按 Esc 取消。
    </p>
    <p v-else-if="submitBlockedReason" class="text-[12px] leading-relaxed text-muted-foreground">
      {{ submitBlockedReason }}
    </p>
    <p v-else-if="pageEmptyNotice" class="text-[12px] leading-relaxed text-muted-foreground">
      {{ pageEmptyNotice }}
    </p>
    <div v-else class="flex items-center gap-1.5 text-[11px] text-muted-foreground">
      <MousePointerClick class="size-3.5 shrink-0" />
      <span>双击改字 · 拖动移位 · 方向键微调 · Delete 删除</span>
    </div>

    <p
      v-if="editing.lastWarning.value"
      class="text-[12px] leading-relaxed text-amber-700"
      role="status"
    >
      {{ editing.lastWarning.value }}
    </p>

    <div
      v-if="selectedDraft"
      class="shrink-0 rounded-md border border-primary/30 bg-primary/[0.04] p-2.5"
    >
      <div class="flex items-center justify-between gap-2">
        <span class="text-[11px] font-medium text-foreground">
          {{ selectedDraft.isNew ? "新增" : "选中" }}第 {{ selectedDraft.pageIndex + 1 }} 页文本
          <span v-if="selectedDraft.isNew" class="ml-1 text-emerald-700">（新增）</span>
          <span v-else-if="selectedDraft.removed" class="ml-1 text-red-600">（已标记删除）</span>
        </span>
        <div class="flex items-center gap-1">
          <Button
            type="button"
            variant="ghost"
            size="xs"
            :disabled="busy || inspecting || selectedDraft.removed"
            title="删除该段文本"
            @click="editing.removeByKey(selectedDraft.blockKey)"
          >
            <Trash2 class="size-3" />
            删除
          </Button>
          <Button
            v-if="!selectedDraft.isNew && selectedIsModified"
            type="button"
            variant="ghost"
            size="xs"
            :disabled="busy || inspecting"
            @click="revert(selectedDraft.blockKey)"
          >
            <RotateCcw class="size-3" />
            还原
          </Button>
        </div>
      </div>

      <textarea
        :value="selectedDraft.removed ? '' : selectedDraft.text"
        rows="2"
        :maxlength="MAX_TEXT_EDIT_LENGTH"
        :disabled="busy || inspecting"
        placeholder="输入替换内容（清空即删除此段）"
        class="mt-2 w-full resize-none rounded border border-foreground/15 bg-background px-2 py-1.5 text-[12px] leading-snug text-foreground outline-none focus:border-primary"
        @input="handleSelectedTextInput"
      />

      <div class="mt-2 flex flex-wrap items-center gap-2 text-[11px] text-muted-foreground">
        <label class="flex items-center gap-1">
          <span>字号</span>
          <input
            type="number"
            min="4"
            max="200"
            step="0.5"
            :value="Math.round(selectedDraft.fontSize * 10) / 10"
            :disabled="busy || inspecting || selectedDraft.removed"
            class="w-15 rounded border border-foreground/15 bg-background px-1.5 py-0.5 text-[11px] text-foreground outline-none focus:border-primary"
            @input="handleFontSizeInput"
          />
          <span class="text-[10px]">pt</span>
        </label>

        <label class="flex items-center gap-1">
          <span>颜色</span>
          <input
            type="color"
            :value="selectedDraft.color ?? '#111827'"
            :disabled="busy || inspecting || selectedDraft.removed"
            class="h-5 w-7 cursor-pointer rounded border border-foreground/15 bg-background p-0.5"
            @input="handleColorInput"
          />
        </label>
        <Button
          v-if="selectedDraft.color !== null"
          type="button"
          variant="ghost"
          size="xs"
          class="h-5 px-1.5 text-[10px]"
          :disabled="busy || inspecting"
          @click="editing.updateColorByKey(selectedDraft.blockKey, null)"
        >
          原色
        </Button>
      </div>

      <div class="mt-2 flex items-center gap-2 text-[11px] text-muted-foreground">
        <label class="flex items-center gap-1">
          <span>ΔX</span>
          <input
            type="number"
            step="0.5"
            :value="Math.round(selectedDraft.dx * 10) / 10"
            :disabled="busy || inspecting || selectedDraft.removed"
            class="w-16 rounded border border-foreground/15 bg-background px-1.5 py-0.5 text-[11px] text-foreground outline-none focus:border-primary"
            @input="handleOffsetInput('dx', $event)"
          />
        </label>
        <label class="flex items-center gap-1">
          <span>ΔY</span>
          <input
            type="number"
            step="0.5"
            :value="Math.round(selectedDraft.dy * 10) / 10"
            :disabled="busy || inspecting || selectedDraft.removed"
            class="w-16 rounded border border-foreground/15 bg-background px-1.5 py-0.5 text-[11px] text-foreground outline-none focus:border-primary"
            @input="handleOffsetInput('dy', $event)"
          />
        </label>
        <span class="text-[10px]">pt</span>
        <Button
          v-if="selectedDraft.dx !== 0 || selectedDraft.dy !== 0"
          type="button"
          variant="ghost"
          size="xs"
          class="ml-auto h-5 px-1.5 text-[10px]"
          :disabled="busy || inspecting"
          @click="editing.moveToByKey(selectedDraft.blockKey, 0, 0)"
        >
          归位
        </Button>
      </div>
    </div>

    <Collapsible
      v-model:open="searchOpen"
      class="shrink-0 rounded-md border border-foreground/[0.08] bg-background/50"
    >
      <CollapsibleTrigger
        type="button"
        class="flex w-full items-center justify-between gap-2 px-2.5 py-2 text-left text-[12px] font-medium text-foreground hover:bg-foreground/[0.03]"
      >
        <span class="flex items-center gap-1.5">
          <Search class="size-3.5 text-muted-foreground" />
          <span>查找与替换</span>
          <span
            v-if="findQuery"
            class="rounded-full bg-primary/10 px-1.5 py-0.2 text-[10px] text-primary"
          >
            {{ searchMatches.length }} 处
          </span>
        </span>
        <ChevronDown
          class="size-3.5 text-muted-foreground transition-transform"
          :class="{ 'rotate-180': searchOpen }"
        />
      </CollapsibleTrigger>
      <CollapsibleContent class="border-t border-foreground/[0.06] px-2.5 py-2.5">
        <div class="flex flex-col gap-2">
          <input
            v-model="findQuery"
            type="text"
            placeholder="查找文本…"
            :disabled="busy || inspecting"
            class="w-full rounded border border-foreground/15 bg-background px-2 py-1 text-[12px] text-foreground outline-none focus:border-primary"
          />
          <input
            v-model="replaceValue"
            type="text"
            :maxlength="MAX_TEXT_EDIT_LENGTH"
            placeholder="替换为…"
            :disabled="busy || inspecting"
            class="w-full rounded border border-foreground/15 bg-background px-2 py-1 text-[12px] text-foreground outline-none focus:border-primary"
          />
          <div
            class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-muted-foreground"
          >
            <div class="flex items-center gap-2">
              <Button
                v-if="pageCount > 1"
                type="button"
                :variant="scopeAllPages ? 'default' : 'outline'"
                size="xs"
                class="h-5 px-1.5 text-[10px]"
                @click="scopeAllPages = !scopeAllPages"
              >
                {{ scopeAllPages ? "全文档" : "仅本页" }}
              </Button>
              <Button
                type="button"
                :variant="caseSensitive ? 'default' : 'outline'"
                size="xs"
                class="h-5 px-1.5 text-[10px]"
                @click="caseSensitive = !caseSensitive"
              >
                区分大小写
              </Button>
            </div>
            <span v-if="editing.loadingAllPages.value" class="text-[10px]">扫描全文档…</span>
            <span v-else-if="findQuery && searchMatches.length > 0" class="text-[10px]">
              {{ matchCursor + 1 }} / {{ searchMatches.length }}
            </span>
            <span v-else-if="findQuery" class="text-[10px]">无匹配</span>
          </div>

          <div class="flex flex-wrap items-center gap-1">
            <Button
              type="button"
              variant="outline"
              size="icon"
              class="size-6 rounded-sm"
              :disabled="busy || inspecting || searchMatches.length === 0"
              title="上一处"
              aria-label="上一处"
              @click="navigateMatch(-1)"
            >
              <ChevronUp class="size-3.5" />
            </Button>
            <Button
              type="button"
              variant="outline"
              size="icon"
              class="size-6 rounded-sm"
              :disabled="busy || inspecting || searchMatches.length === 0"
              title="下一处"
              aria-label="下一处"
              @click="navigateMatch(1)"
            >
              <ChevronDown class="size-3.5" />
            </Button>
            <Button
              type="button"
              variant="outline"
              size="xs"
              :disabled="busy || inspecting || searchMatches.length === 0"
              @click="handleReplaceCurrent"
            >
              替换
            </Button>
            <Button
              type="button"
              variant="default"
              size="xs"
              :disabled="busy || inspecting || searchMatches.length === 0"
              @click="handleReplaceAll"
            >
              <Replace class="size-3" />
              全部替换
            </Button>
          </div>

          <p v-if="replaceStatus" class="text-[11px] text-emerald-700" role="status">
            {{ replaceStatus }}
          </p>
        </div>
      </CollapsibleContent>
    </Collapsible>

    <ol v-if="changes.length" class="flex min-h-0 flex-1 flex-col gap-2 overflow-auto pr-1 pb-1">
      <li
        v-for="change in changes"
        :key="change.key"
        class="cursor-pointer rounded-md border px-3 py-2 transition-colors"
        :class="
          editing.errorKey.value === change.key
            ? 'border-red-500/70 bg-red-500/[0.06]'
            : editing.selectedKey.value === change.key
              ? 'border-primary/60 bg-primary/[0.06]'
              : 'border-foreground/[0.08] bg-background/60 hover:border-foreground/20'
        "
        @click="focusChange(change.key, change.page)"
      >
        <div class="flex items-start justify-between gap-2">
          <div class="min-w-0 flex-1">
            <div class="flex flex-wrap items-center gap-1.5 text-[11px] text-muted-foreground">
              <span>第 {{ change.page }} 页</span>
              <span v-if="change.isNew" class="font-medium text-emerald-700">新增</span>
              <span v-else-if="change.removed" class="text-red-600">已删除</span>
              <span v-else-if="change.moved" class="flex items-center gap-1 text-amber-700">
                <Move class="size-3" />
                {{ change.dx }} / {{ change.dy }} pt
              </span>
              <span v-if="change.fontSizeChanged || change.isNew" class="text-[10px]">
                {{ change.fontSize }}pt
              </span>
              <span
                v-if="change.color"
                class="inline-block size-2.5 rounded-full border border-foreground/20"
                :style="{ backgroundColor: change.color }"
                :title="`颜色 ${change.color}`"
              />
              <span v-if="editing.errorKey.value === change.key" class="font-medium text-red-600">
                匹配冲突，请撤销或缩小范围
              </span>
            </div>
            <p
              v-if="!change.isNew"
              class="mt-0.5 truncate text-[12px] text-foreground"
              :title="change.original"
            >
              {{ change.original }}
            </p>
            <p
              v-if="!change.removed && (change.isNew || change.text !== change.original)"
              class="mt-0.5 truncate text-[12px] font-medium"
              :class="change.isNew ? 'text-emerald-700' : 'text-amber-700'"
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
            @click.stop="revert(change.key)"
            >{{ change.isNew ? "删除" : "撤销" }}</Button
          >
        </div>
      </li>
    </ol>
  </div>
</template>
