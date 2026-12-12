import { computed, reactive, ref, type Ref } from "vue";
import type { PdfRect2D, TextEditChange } from "../types";
import type { TextBlock } from "./textBlocks";

export const MAX_TEXT_EDIT_CHANGES = 200;
export const MAX_TEXT_EDIT_LENGTH = 2000;

/** 一条未提交的文本改动：保留原始块信息（用于定位并擦除原文）与当前编辑结果。 */
export interface TextEditDraft {
  blockKey: string;
  pageIndex: number;
  rects: PdfRect2D[];
  original: string;
  text: string;
  removed: boolean;
  /** 相对原始基线的位移（PDF 单位，y 轴向上）。 */
  dx: number;
  dy: number;
  fontSize: number;
  baselineX: number;
  baselineY: number;
}

export interface TextEditPayloadEntry {
  key: string;
  change: TextEditChange;
}

function hasMeaningfulChange(draft: TextEditDraft): boolean {
  return draft.removed || draft.text !== draft.original || draft.dx !== 0 || draft.dy !== 0;
}

export function useTextEditing(locked: Ref<boolean>) {
  const enabled = ref(false);
  const selectedKey = ref<string | null>(null);
  const errorKey = ref<string | null>(null);
  const lastWarning = ref("");
  const drafts = reactive(new Map<string, TextEditDraft>());
  const blocks = reactive(new Map<number, TextBlock[]>());

  const dirty = computed(() => drafts.size > 0);
  const changeCount = computed(() => drafts.size);

  function registerBlocks(pageIndex: number, list: TextBlock[]) {
    blocks.set(pageIndex, list);
  }

  function clearBlocks() {
    blocks.clear();
  }

  function blockOf(key: string): TextBlock | undefined {
    for (const list of blocks.values()) {
      const found = list.find((block) => block.key === key);
      if (found) return found;
    }
    return undefined;
  }

  function draftOf(block: TextBlock): TextEditDraft {
    return (
      drafts.get(block.key) ?? {
        blockKey: block.key,
        pageIndex: block.pageIndex,
        rects: block.rects,
        original: block.text,
        text: block.text,
        removed: false,
        dx: 0,
        dy: 0,
        fontSize: block.fontSize,
        baselineX: block.baselineX,
        baselineY: block.baselineY,
      }
    );
  }

  function commit(draft: TextEditDraft): boolean {
    if (locked.value) return false;
    lastWarning.value = "";
    if (errorKey.value === draft.blockKey) {
      errorKey.value = null;
    }
    if (!hasMeaningfulChange(draft)) {
      drafts.delete(draft.blockKey);
      return true;
    }
    if (!drafts.has(draft.blockKey) && drafts.size >= MAX_TEXT_EDIT_CHANGES) {
      lastWarning.value = `单次最多保存 ${MAX_TEXT_EDIT_CHANGES} 处改动，请先应用当前修改。`;
      return false;
    }
    let nextText = draft.text;
    if (!draft.removed && nextText.length > MAX_TEXT_EDIT_LENGTH) {
      nextText = nextText.slice(0, MAX_TEXT_EDIT_LENGTH);
      lastWarning.value = `单段文本最多 ${MAX_TEXT_EDIT_LENGTH} 个字符，已自动截断。`;
    }
    drafts.set(draft.blockKey, { ...draft, text: nextText });
    return true;
  }

  function updateText(block: TextBlock, text: string) {
    // 清空内容等价于删除该段文本，避免提交空字符串被后端拒绝。
    commit({ ...draftOf(block), text, removed: text.trim().length === 0 });
  }

  function removeBlock(block: TextBlock) {
    commit({ ...draftOf(block), removed: true });
  }

  function restoreByKey(key: string) {
    if (locked.value) return;
    drafts.delete(key);
    if (selectedKey.value === key) selectedKey.value = null;
    if (errorKey.value === key) errorKey.value = null;
    lastWarning.value = "";
  }

  function restoreBlock(block: TextBlock) {
    restoreByKey(block.key);
  }

  function moveBy(block: TextBlock, dx: number, dy: number) {
    const base = draftOf(block);
    commit({ ...base, dx: base.dx + dx, dy: base.dy + dy });
  }

  function moveTo(block: TextBlock, dx: number, dy: number) {
    commit({ ...draftOf(block), dx, dy });
  }

  function select(key: string | null) {
    selectedKey.value = key;
  }

  function markError(key: string | null) {
    errorKey.value = key;
  }

  function reset() {
    drafts.clear();
    selectedKey.value = null;
    errorKey.value = null;
    lastWarning.value = "";
  }

  function setEnabled(value: boolean) {
    enabled.value = value;
    if (!value) {
      reset();
      clearBlocks();
    }
  }

  function payloadEntries(): TextEditPayloadEntry[] {
    return [...drafts.values()].map((draft) => ({
      key: draft.blockKey,
      change: {
        pageIndex: draft.pageIndex,
        rects: draft.rects,
        original: draft.original,
        text: draft.removed ? "" : draft.text,
        x: draft.baselineX + draft.dx,
        y: draft.baselineY + draft.dy,
        fontSize: draft.fontSize,
        removed: draft.removed,
      },
    }));
  }

  /** 转成后端契约；文本为空表示仅删除。 */
  function payload(): TextEditChange[] {
    return payloadEntries().map((entry) => entry.change);
  }

  return {
    enabled,
    selectedKey,
    errorKey,
    lastWarning,
    drafts,
    blocks,
    dirty,
    changeCount,
    registerBlocks,
    clearBlocks,
    blockOf,
    draftOf,
    updateText,
    removeBlock,
    restoreByKey,
    restoreBlock,
    moveBy,
    moveTo,
    select,
    markError,
    reset,
    setEnabled,
    payloadEntries,
    payload,
  };
}

export type TextEditing = ReturnType<typeof useTextEditing>;
