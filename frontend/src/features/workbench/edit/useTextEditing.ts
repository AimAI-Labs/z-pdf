import { computed, reactive, ref, type Ref } from "vue";
import type { PdfRect2D, TextEditChange } from "../types";
import type { TextBlock } from "./textBlocks";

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

function hasMeaningfulChange(draft: TextEditDraft): boolean {
  return draft.removed || draft.text !== draft.original || draft.dx !== 0 || draft.dy !== 0;
}

export function useTextEditing(locked: Ref<boolean>) {
  const enabled = ref(false);
  const selectedKey = ref<string | null>(null);
  const drafts = reactive(new Map<string, TextEditDraft>());
  const blocks = reactive(new Map<number, TextBlock[]>());
  const pageCount = ref(0);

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

  function commit(draft: TextEditDraft) {
    if (locked.value) return;
    if (hasMeaningfulChange(draft)) drafts.set(draft.blockKey, draft);
    else drafts.delete(draft.blockKey);
  }

  function updateText(block: TextBlock, text: string) {
    // 清空内容等价于删除该段文本，避免提交空字符串被后端拒绝。
    commit({ ...draftOf(block), text, removed: text.trim().length === 0 });
  }

  function removeBlock(block: TextBlock) {
    commit({ ...draftOf(block), removed: true });
  }

  function restoreBlock(block: TextBlock) {
    if (locked.value) return;
    drafts.delete(block.key);
    if (selectedKey.value === block.key) selectedKey.value = null;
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

  function reset() {
    drafts.clear();
    selectedKey.value = null;
  }

  function setEnabled(value: boolean) {
    enabled.value = value;
    if (!value) {
      reset();
      clearBlocks();
    }
  }

  /** 转成后端契约；文本为空表示仅删除。 */
  function payload(): TextEditChange[] {
    return [...drafts.values()].map((draft) => ({
      pageIndex: draft.pageIndex,
      rects: draft.rects,
      original: draft.original,
      text: draft.removed ? "" : draft.text,
      x: draft.baselineX + draft.dx,
      y: draft.baselineY + draft.dy,
      fontSize: draft.fontSize,
      removed: draft.removed,
    }));
  }

  return {
    enabled,
    selectedKey,
    drafts,
    blocks,
    pageCount,
    dirty,
    changeCount,
    registerBlocks,
    clearBlocks,
    blockOf,
    draftOf,
    updateText,
    removeBlock,
    restoreBlock,
    moveBy,
    moveTo,
    select,
    reset,
    setEnabled,
    payload,
  };
}

export type TextEditing = ReturnType<typeof useTextEditing>;
