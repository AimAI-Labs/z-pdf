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
  isNew: boolean;
  /** 相对原始基线的位移（PDF 单位，y 轴向上）。 */
  dx: number;
  dy: number;
  fontSize: number;
  originalFontSize: number;
  color: string | null;
  rotation: number;
  baselineX: number;
  baselineY: number;
}

export interface TextEditPayloadEntry {
  key: string;
  change: TextEditChange;
}

export interface TextSearchMatch {
  key: string;
  pageIndex: number;
  text: string;
  isNew: boolean;
}

function replaceSubstringAll(
  source: string,
  query: string,
  replacement: string,
  caseSensitive: boolean,
): string {
  if (!query) return source;
  if (caseSensitive) {
    return source.split(query).join(replacement);
  }
  const lowerSource = source.toLowerCase();
  const lowerQuery = query.toLowerCase();
  let index = lowerSource.indexOf(lowerQuery);
  if (index < 0) return source;
  let result = "";
  let cursor = 0;
  while (index >= 0) {
    result += source.slice(cursor, index) + replacement;
    cursor = index + query.length;
    index = lowerSource.indexOf(lowerQuery, cursor);
  }
  result += source.slice(cursor);
  return result;
}

interface DraftSnapshot {
  entries: [string, TextEditDraft][];
  selectedKey: string | null;
}

export function isDraftModified(draft: TextEditDraft): boolean {
  return (
    draft.isNew ||
    draft.removed ||
    draft.text !== draft.original ||
    draft.dx !== 0 ||
    draft.dy !== 0 ||
    Math.abs(draft.fontSize - draft.originalFontSize) > 1e-3 ||
    draft.color !== null
  );
}

function sameDraft(left: TextEditDraft | undefined, right: TextEditDraft | undefined): boolean {
  if (!left || !right) return left === right;
  return (
    left.text === right.text &&
    left.removed === right.removed &&
    left.isNew === right.isNew &&
    left.dx === right.dx &&
    left.dy === right.dy &&
    left.fontSize === right.fontSize &&
    left.color === right.color &&
    left.rotation === right.rotation
  );
}

function hexToRgb(hex: string | null): [number, number, number] | undefined {
  if (!hex) return undefined;
  const match = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(hex);
  if (!match) return undefined;
  return [
    Math.round((Number.parseInt(match[1], 16) / 255) * 1000) / 1000,
    Math.round((Number.parseInt(match[2], 16) / 255) * 1000) / 1000,
    Math.round((Number.parseInt(match[3], 16) / 255) * 1000) / 1000,
  ];
}

export function estimateNewTextRect(draft: TextEditDraft): PdfRect2D {
  const lines = (draft.text || " ").split("\n");
  let maxUnits = 3;
  for (const line of lines) {
    let units = 0;
    for (const ch of line) {
      units += ch.charCodeAt(0) > 127 ? 1 : 0.58;
    }
    maxUnits = Math.max(maxUnits, units);
  }
  const size = Math.max(4, draft.fontSize);
  const x = draft.baselineX + draft.dx;
  const y = draft.baselineY + draft.dy;
  const width = Math.max(size * 2.5, maxUnits * size + size * 0.4);
  const lineHeight = size * 1.25;
  return {
    x1: x,
    y1: y - size * 0.24 - (lines.length - 1) * lineHeight,
    x2: x + width,
    y2: y + size * 0.86,
  };
}

export function useTextEditing(locked: Ref<boolean>) {
  const enabled = ref(false);
  const insertMode = ref(false);
  const selectedKey = ref<string | null>(null);
  const errorKey = ref<string | null>(null);
  const lastWarning = ref("");
  const showAllBoxes = ref(false);
  const loadingAllPages = ref(false);
  const allPagesLoaded = ref(false);
  const locateRequest = ref<{ key: string; token: number } | null>(null);
  const drafts = reactive(new Map<string, TextEditDraft>());
  const blocks = reactive(new Map<number, TextBlock[]>());
  const undoStack = ref<DraftSnapshot[]>([]);
  const redoStack = ref<DraftSnapshot[]>([]);

  let locateToken = 0;
  let newBlockSeq = 0;
  let documentLoader: (() => Promise<void>) | null = null;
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
    allPagesLoaded.value = false;
  }

  function registerDocumentLoader(loader: (() => Promise<void>) | null) {
    documentLoader = loader;
    allPagesLoaded.value = false;
  }

  async function ensureAllPagesLoaded() {
    if (allPagesLoaded.value || loadingAllPages.value || !documentLoader) return;
    loadingAllPages.value = true;
    try {
      await documentLoader();
      allPagesLoaded.value = true;
    } finally {
      loadingAllPages.value = false;
    }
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
        isNew: false,
        dx: 0,
        dy: 0,
        fontSize: block.fontSize,
        originalFontSize: block.fontSize,
        color: null,
        rotation: block.rotation ?? 0,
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
    const meaningful = isDraftModified(draft);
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

  function addTextAt(
    pageIndex: number,
    x: number,
    y: number,
    fontSize = 12,
    text = "新文本",
  ): string | undefined {
    if (locked.value) return undefined;
    const clampedSize = Math.min(200, Math.max(4, fontSize));
    const key = `new:${pageIndex}:${++newBlockSeq}`;
    const draft: TextEditDraft = {
      blockKey: key,
      pageIndex,
      rects: [],
      original: "",
      text,
      removed: false,
      isNew: true,
      dx: 0,
      dy: 0,
      fontSize: clampedSize,
      originalFontSize: clampedSize,
      color: null,
      rotation: 0,
      baselineX: x,
      baselineY: y,
    };
    if (!commit(draft)) return undefined;
    selectedKey.value = key;
    return key;
  }

  function updateText(block: TextBlock, text: string) {
    updateTextByKey(block.key, text, block);
  }

  function updateTextByKey(key: string, text: string, fallbackBlock?: TextBlock) {
    const base = drafts.get(key) ?? (fallbackBlock ? draftOf(fallbackBlock) : draftByKey(key));
    if (!base) return;
    if (base.isNew) {
      if (text.trim().length === 0) {
        restoreByKey(key);
        return;
      }
      commit({ ...base, text, removed: false });
      return;
    }
    // 清空内容等价于删除该段文本，避免提交空字符串被后端拒绝。
    commit({ ...base, text, removed: text.trim().length === 0 });
  }

  function updateFontSizeByKey(key: string, fontSize: number, fallbackBlock?: TextBlock) {
    if (!Number.isFinite(fontSize)) return;
    const base = drafts.get(key) ?? (fallbackBlock ? draftOf(fallbackBlock) : draftByKey(key));
    if (!base) return;
    const nextSize = Math.round(Math.min(200, Math.max(4, fontSize)) * 10) / 10;
    commit({ ...base, fontSize: nextSize });
  }

  function updateColorByKey(key: string, color: string | null, fallbackBlock?: TextBlock) {
    if (color !== null && !/^#[0-9a-f]{6}$/i.test(color)) return;
    const base = drafts.get(key) ?? (fallbackBlock ? draftOf(fallbackBlock) : draftByKey(key));
    if (!base) return;
    commit({ ...base, color: color ? color.toLowerCase() : null });
  }

  function removeBlock(block: TextBlock) {
    removeByKey(block.key, block);
  }

  function removeByKey(key: string, fallbackBlock?: TextBlock) {
    const base = drafts.get(key) ?? (fallbackBlock ? draftOf(fallbackBlock) : draftByKey(key));
    if (!base) return;
    if (base.isNew) {
      restoreByKey(key);
      return;
    }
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

  function findMatches(
    query: string,
    options: { caseSensitive?: boolean; pageIndex?: number } = {},
  ): TextSearchMatch[] {
    if (!query) return [];
    const caseSensitive = options.caseSensitive === true;
    const needle = caseSensitive ? query : query.toLowerCase();
    const pageSet = new Set<number>();
    if (options.pageIndex !== undefined) {
      pageSet.add(options.pageIndex);
    } else {
      for (const pageIdx of blocks.keys()) pageSet.add(pageIdx);
      for (const draft of drafts.values()) pageSet.add(draft.pageIndex);
    }
    const pages = [...pageSet].sort((a, b) => a - b);
    const matches: TextSearchMatch[] = [];

    for (const pageIndex of pages) {
      const list = blocks.get(pageIndex) ?? [];
      for (const block of list) {
        const draft = drafts.get(block.key);
        if (draft?.removed) continue;
        const text = draft ? draft.text : block.text;
        const hay = caseSensitive ? text : text.toLowerCase();
        if (hay.includes(needle)) {
          matches.push({ key: block.key, pageIndex, text, isNew: false });
        }
      }
      for (const draft of drafts.values()) {
        if (!draft.isNew || draft.pageIndex !== pageIndex || draft.removed) continue;
        const hay = caseSensitive ? draft.text : draft.text.toLowerCase();
        if (hay.includes(needle)) {
          matches.push({ key: draft.blockKey, pageIndex, text: draft.text, isNew: true });
        }
      }
    }
    return matches;
  }

  function replaceInBlock(
    key: string,
    query: string,
    replacement: string,
    caseSensitive = false,
  ): boolean {
    if (!query || locked.value) return false;
    const base = draftByKey(key);
    if (!base || base.removed) return false;
    const nextText = replaceSubstringAll(base.text, query, replacement, caseSensitive);
    if (nextText === base.text) return false;
    updateTextByKey(key, nextText);
    return true;
  }

  function replaceAll(
    query: string,
    replacement: string,
    options: { caseSensitive?: boolean; pageIndex?: number } = {},
  ): number {
    if (!query || locked.value) return 0;
    const caseSensitive = options.caseSensitive === true;
    const matches = findMatches(query, options);
    if (matches.length === 0) return 0;
    const batchSnapshot = captureSnapshot();
    let changed = 0;
    for (const match of matches) {
      const base = draftByKey(match.key);
      if (!base || base.removed) continue;
      const nextText = replaceSubstringAll(base.text, query, replacement, caseSensitive);
      if (nextText === base.text) continue;
      if (base.isNew && nextText.trim().length === 0) {
        drafts.delete(base.blockKey);
        changed++;
        continue;
      }
      const ok = commit(
        {
          ...base,
          text: nextText,
          removed: !base.isNew && nextText.trim().length === 0,
        },
        false,
      );
      if (!ok) break;
      changed++;
    }
    if (changed > 0) {
      pushUndo(batchSnapshot);
    }
    return changed;
  }

  function reset(recordHistory = true) {
    endDrag();
    insertMode.value = false;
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
      insertMode.value = false;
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
    return [...drafts.values()].map((draft) => {
      const rgb = hexToRgb(draft.color);
      const change: TextEditChange = {
        pageIndex: draft.pageIndex,
        rects: draft.rects,
        original: draft.original,
        text: draft.removed ? "" : draft.text,
        x: draft.baselineX + draft.dx,
        y: draft.baselineY + draft.dy,
        fontSize: draft.fontSize,
        removed: draft.removed,
      };
      if (rgb) change.color = rgb;
      if (Math.abs(draft.rotation) >= 0.5) change.rotation = draft.rotation;
      return { key: draft.blockKey, change };
    });
  }

  /** 转成后端契约；文本为空表示仅删除。 */
  function payload(): TextEditChange[] {
    return payloadEntries().map((entry) => entry.change);
  }

  return {
    enabled,
    insertMode,
    selectedKey,
    selectedDraft,
    errorKey,
    lastWarning,
    showAllBoxes,
    loadingAllPages,
    allPagesLoaded,
    locateRequest,
    drafts,
    blocks,
    dirty,
    changeCount,
    canUndo,
    canRedo,
    registerBlocks,
    clearBlocks,
    registerDocumentLoader,
    ensureAllPagesLoaded,
    findMatches,
    replaceInBlock,
    replaceAll,
    blockOf,
    draftOf,
    draftByKey,
    addTextAt,
    updateText,
    updateTextByKey,
    updateFontSizeByKey,
    updateColorByKey,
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
