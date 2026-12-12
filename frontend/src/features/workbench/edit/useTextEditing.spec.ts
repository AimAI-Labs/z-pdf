import { ref } from "vue";
import { describe, expect, it } from "vite-plus/test";
import type { TextBlock } from "./textBlocks";
import { MAX_TEXT_EDIT_CHANGES, MAX_TEXT_EDIT_LENGTH, useTextEditing } from "./useTextEditing";

function makeBlock(key: string, pageIndex: number, text: string, x = 72, y = 700): TextBlock {
  return {
    key,
    pageIndex,
    text,
    rects: [{ x1: x, y1: y - 2, x2: x + 40, y2: y + 10 }],
    bbox: { x1: x, y1: y - 2, x2: x + 40, y2: y + 10 },
    baselineX: x,
    baselineY: y,
    fontSize: 12,
  };
}

describe("useTextEditing", () => {
  it("supports edit, move, delete, and offline restoreByKey", () => {
    const editing = useTextEditing(ref(false));
    editing.setEnabled(true);
    const blockA = makeBlock("0:0", 0, "Alpha");
    const blockB = makeBlock("1:0", 1, "Beta");
    editing.registerBlocks(0, [blockA]);
    editing.registerBlocks(1, [blockB]);

    editing.updateText(blockA, "Alpha 2");
    editing.moveBy(blockB, 10, -5);
    expect(editing.changeCount.value).toBe(2);

    // 模拟滚出视口后清理页块缓存，依然能够直接通过 key 撤销改动。
    editing.clearBlocks();
    editing.select("1:0");
    editing.markError("1:0");
    editing.restoreByKey("1:0");
    expect(editing.changeCount.value).toBe(1);
    expect(editing.selectedKey.value).toBeNull();
    expect(editing.errorKey.value).toBeNull();
  });

  it("coalesces drag gestures into a single undo/redo step", () => {
    const editing = useTextEditing(ref(false));
    editing.setEnabled(true);
    const block = makeBlock("0:0", 0, "DragMe");
    editing.registerBlocks(0, [block]);

    editing.beginDrag();
    editing.moveTo(block, 2, 3);
    editing.moveTo(block, 5, 7);
    editing.moveTo(block, 12, -4);
    editing.endDrag();

    expect(editing.draftOf(block).dx).toBe(12);
    expect(editing.canUndo.value).toBe(true);
    expect(editing.undo()).toBe(true);
    expect(editing.dirty.value).toBe(false);
    expect(editing.canRedo.value).toBe(true);
    expect(editing.redo()).toBe(true);
    expect(editing.draftOf(block).dx).toBe(12);
    expect(editing.draftOf(block).dy).toBe(-4);
  });

  it("enforces max change count and max text length while preserving payload key mapping", () => {
    const editing = useTextEditing(ref(false));
    editing.setEnabled(true);
    for (let i = 0; i < MAX_TEXT_EDIT_CHANGES; i++) {
      const b = makeBlock(`0:${i}`, 0, `Item ${i}`);
      editing.updateText(b, `New ${i}`);
    }
    expect(editing.changeCount.value).toBe(MAX_TEXT_EDIT_CHANGES);

    const extra = makeBlock("0:overflow", 0, "Extra");
    editing.updateText(extra, "Blocked");
    expect(editing.changeCount.value).toBe(MAX_TEXT_EDIT_CHANGES);
    expect(editing.lastWarning.value).toContain(`${MAX_TEXT_EDIT_CHANGES}`);

    editing.restoreByKey("0:0");
    const longText = "a".repeat(MAX_TEXT_EDIT_LENGTH + 50);
    editing.updateText(extra, longText);
    const entries = editing.payloadEntries();
    const matched = entries.find((entry) => entry.key === "0:overflow");
    expect(matched?.change.text.length).toBe(MAX_TEXT_EDIT_LENGTH);
  });
});
