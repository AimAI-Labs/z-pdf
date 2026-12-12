import { computed, reactive, ref, type Ref } from "vue";
import type { PdfRect2D, TextEditChange } from "../types";
import type { TextBlock } from "./textBlocks";

export const MAX_TEXT_EDIT_CHANGES = 200;
export const MAX_TEXT_EDIT_LENGTH = 2000;
const MAX_UNDO_HISTORY = 50;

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

interface DraftSnapshot {
  entries: [string, TextEditDraft][];
  selectedKey: string | null;
}

function hasMeaningfulChange(draft: TextEditDraft): boolean {
  return draft.removed || draft.text !== draft.original || draft.dx !== 0 || draft.dy !== 0;
}

function sameDraft(left: TextEditDraft | undefined, right: TextEditDraft | undefined): boolean {
  if (!left || !right) return left === right;
  return (
    left.text === right.text &&
    left.removed === right.removed &&
    left.dx === right.dx &&
    left.dy === right.dy &&
    left.fontSize === right.fontSize
  );
}

export function useTextEditing(locked: Ref<boolean>) {
  const enabled = ref(false);
  const selectedKey = ref<string | null>(null);
  const errorKey = ref<string | null>(null);
  const lastWarning = ref("");
  const showAllBoxes = ref(false);
  const locateRequest = ref<{ key: string; token: number } | null>(null);
  const drafts = reactive(new Map<string, TextEditDraft>());
  const blocks = reactive(new Map<number, TextBlock[]>());
  const undoStack = ref<DraftSnapshot[]>([]);
  const redoStack = ref<DraftSnapshot[]>([]);

  let locateToken = 0;
  let dragSnapshot: DraftSnapshot | null = null;
  let dragDirty = false;

  const dirty = computed(() => drafts.size > 0);
  const changeCount = computed(() => drafts.size);
  const canUndo = computed(() => undoStack.value.length > 0);
  const canRedo = computed(() => redoStack.value.length > 0);

  function captureSnapshot(): DraftSnapshot {
    const entries: [string, TextEditDraft][] = [];
    for (const [key, draft] of drafts.entries()) {
      entries.push([key, { ...draft }]);
    }
    return { entries, selectedKey: selectedKey.value };
  }

  function pushUndo(snapshot: DraftSnapshot) {
    undoStack.value.push(snapshot);
    if (undoStack.value.length > MAX_UNDO_HISTORY) {
      undoStack.value.shift();
    }
    redoStack.value = [];
  }

  function restoreSnapshot(snapshot: DraftSnapshot) {
    drafts.clear();
    for (const [key, draft] of snapshot.entries) {
      drafts.set(key, { ...draft });
    }
    selectedKey.value = snapshot.selectedKey;
    errorKey.value = null;
    lastWarning.value = "";
  }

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

  function draftByKey(key: string): TextEditDraft | undefined {
    const existing = drafts.get(key);
    if (existing) return existing;
    const block = blockOf(key);
    return block ? draftOf(block) : undefined;
  }

  const selectedDraft = computed<TextEditDraft | undefined>(() =>
    selectedKey.value ? draftByKey(selectedKey.value) : undefined,
  );

  function commit(draft: TextEditDraft, recordHistory = true): boolean {
    if (locked.value) return false;
    lastWarning.value = "";
    if (errorKey.value === draft.blockKey) {
      errorKey.value = null;
    }

    const previous = drafts.get(draft.blockKey);
    const meaningful = hasMeaningfulChange(draft);
    if (!meaningful) {
      if (!previous) return true;
      if (dragSnapshot !== null) dragDirty = true;
      else if (recordHistory) pushUndo(captureSnapshot());
      drafts.delete(draft.blockKey);
      return true;
    }

    if (!previous && drafts.size >= MAX_TEXT_EDIT_CHANGES) {
      lastWarning.value = `单次最多保存 ${MAX_TEXT_EDIT_CHANGES} 处改动，请先应用当前修改。`;
      return false;
    }

    let nextText = draft.text;
    if (!draft.removed && nextText.length > MAX_TEXT_EDIT_LENGTH) {
      nextText = nextText.slice(0, MAX_TEXT_EDIT_LENGTH);
      lastWarning.value = `单段文本最多 ${MAX_TEXT_EDIT_LENGTH} 个字符，已自动截断。`;
    }
    const nextDraft: TextEditDraft = { ...draft, text: nextText };
    if (sameDraft(previous, nextDraft)) return true;

    if (dragSnapshot !== null) dragDirty = true;
    else if (recordHistory) pushUndo(captureSnapshot());

    drafts.set(draft.blockKey, nextDraft);
    return true;
  }

  function updateText(block: TextBlock, text: string) {
    updateTextByKey(block.key, text, block);
  }

  function updateTextByKey(key: string, text: string, fallbackBlock?: TextBlock) {
    const base = drafts.get(key) ?? (fallbackBlock ? draftOf(fallbackBlock) : draftByKey(key));
    if (!base) return;
    // 清空内容等价于删除该段文本，避免提交空字符串被后端拒绝。
    commit({ ...base, text, removed: text.trim().length === 0 });
  }

  function removeBlock(block: TextBlock) {
    removeByKey(block.key, block);
  }

  function removeByKey(key: string, fallbackBlock?: TextBlock) {
    const base = drafts.get(key) ?? (fallbackBlock ? draftOf(fallbackBlock) : draftByKey(key));
    if (!base) return;
    commit({ ...base, removed: true });
  }

  function restoreByKey(key: string) {
    if (locked.value) return;
    if (drafts.has(key)) {
      pushUndo(captureSnapshot());
      drafts.delete(key);
    }
    if (selectedKey.value === key) selectedKey.value = null;
    if (errorKey.value === key) errorKey.value = null;
    lastWarning.value = "";
  }

  function restoreBlock(block: TextBlock) {
    restoreByKey(block.key);
  }

  function moveBy(block: TextBlock, dx: number, dy: number) {
    moveByByKey(block.key, dx, dy, block);
  }

  function moveByByKey(key: string, dx: number, dy: number, fallbackBlock?: TextBlock) {
    const base = drafts.get(key) ?? (fallbackBlock ? draftOf(fallbackBlock) : draftByKey(key));
    if (!base) return;
    commit({ ...base, dx: base.dx + dx, dy: base.dy + dy });
  }

  function moveTo(block: TextBlock, dx: number, dy: number) {
    moveToByKey(block.key, dx, dy, block);
  }

  function moveToByKey(key: string, dx: number, dy: number, fallbackBlock?: TextBlock) {
    const base = drafts.get(key) ?? (fallbackBlock ? draftOf(fallbackBlock) : draftByKey(key));
    if (!base) return;
    commit({ ...base, dx, dy });
  }

  function beginDrag() {
    if (locked.value || dragSnapshot !== null) return;
    dragSnapshot = captureSnapshot();
    dragDirty = false;
  }

  function endDrag() {
    if (dragSnapshot && dragDirty) {
      pushUndo(dragSnapshot);
    }
    dragSnapshot = null;
    dragDirty = false;
  }

  function undo(): boolean {
    if (locked.value || undoStack.value.length === 0) return false;
    endDrag();
    const prev = undoStack.value.pop()!;
    redoStack.value.push(captureSnapshot());
    restoreSnapshot(prev);
    return true;
  }

  function redo(): boolean {
    if (locked.value || redoStack.value.length === 0) return false;
    endDrag();
    const next = redoStack.value.pop()!;
    undoStack.value.push(captureSnapshot());
    restoreSnapshot(next);
    return true;
  }

  function select(key: string | null) {
    selectedKey.value = key;
  }

  function focusBlock(key: string) {
    selectedKey.value = key;
    locateRequest.value = { key, token: ++locateToken };
  }

  function markError(key: string | null) {
    errorKey.value = key;
  }

  function reset(recordHistory = true) {
    endDrag();
    if (recordHistory) {
      if (drafts.size > 0) {
        pushUndo(captureSnapshot());
      }
    } else {
      undoStack.value = [];
      redoStack.value = [];
    }
    drafts.clear();
    selectedKey.value = null;
    errorKey.value = null;
    lastWarning.value = "";
  }

  function setEnabled(value: boolean) {
    enabled.value = value;
    if (!value) {
      endDrag();
      drafts.clear();
      selectedKey.value = null;
      errorKey.value = null;
      lastWarning.value = "";
      undoStack.value = [];
      redoStack.value = [];
      locateRequest.value = null;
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
    selectedDraft,
    errorKey,
    lastWarning,
    showAllBoxes,
    locateRequest,
    drafts,
    blocks,
    dirty,
    changeCount,
    canUndo,
    canRedo,
    registerBlocks,
    clearBlocks,
    blockOf,
    draftOf,
    draftByKey,
    updateText,
    updateTextByKey,
    removeBlock,
    removeByKey,
    restoreByKey,
    restoreBlock,
    moveBy,
    moveByByKey,
    moveTo,
    moveToByKey,
    beginDrag,
    endDrag,
    undo,
    redo,
    select,
    focusBlock,
    markError,
    reset,
    setEnabled,
    payloadEntries,
    payload,
  };
}

export type TextEditing = ReturnType<typeof useTextEditing>;
