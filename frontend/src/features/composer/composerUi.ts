/**
 * Composer 统一的界面样式常量（对齐主页 PDF 流解析的紧凑 Apple 风格）。
 * 仅用于 composer 视觉层，不改变任何 PDF 坐标/数据语义。
 */

/** 面板分组小标题：11px 紧凑眉题。 */
export const SECTION_TITLE_CLASS =
  "text-[11px] font-semibold uppercase tracking-[0.05em] text-muted-foreground";

/** 表单标签：12px 紧凑标签。 */
export const FIELD_LABEL_CLASS = "block text-[12px] font-medium tracking-[-0.01em] text-foreground";

/** 次级说明标签。 */
export const FIELD_HINT_LABEL_CLASS = "block text-[11px] tracking-[-0.01em] text-muted-foreground";

/** 文本输入 / 数字输入 / 下拉框：8px 圆角、32px 紧凑高度、白底。 */
export const FIELD_CLASS =
  "h-8 w-full rounded-sm border border-input bg-card px-2.5 text-[12px] tracking-[-0.01em] text-foreground transition-colors duration-150 placeholder:text-muted-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring";

/** 等宽字段名输入。 */
export const FIELD_MONO_CLASS =
  "h-8 w-full rounded-sm border border-input bg-card px-2.5 font-mono text-[11px] text-foreground transition-colors duration-150 placeholder:text-muted-foreground focus-visible:border-ring focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring";

/** 工具栏紧凑分组容器（对齐主页画布 Dock 质感）。 */
export const CAPSULE_GROUP_CLASS =
  "composer-controls flex h-8 items-center gap-0.5 rounded-[10px] border border-foreground/[0.08] bg-card p-0.5";

/** 分组内紧凑图标按钮。 */
export const CAPSULE_ICON_BUTTON_CLASS =
  "flex size-7 shrink-0 items-center justify-center rounded-[7px] text-muted-foreground transition-[color,background-color,transform] duration-150 hover:bg-foreground/[0.05] hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring active:scale-[0.95] motion-reduce:active:scale-100 disabled:pointer-events-none disabled:opacity-35";

/** 工具卡片：8px 圆角 + 轻 hairline。 */
export const CARD_CLASS = "rounded-sm border border-foreground/[0.08] bg-card";

export const SPLIT_MODES = [
  { value: "AUTO", label: "智能字段" },
  { value: "TABLE_CELLS", label: "表格框线" },
] as const;
