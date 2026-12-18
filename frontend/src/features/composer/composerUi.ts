/**
 * Composer 统一的 Apple 风格界面样式常量（对齐 frontend/DESIGN.md）。
 * 仅用于 composer 视觉层，不改变任何 PDF 坐标/数据语义。
 */

/** 面板分组小标题：14px 级别的安静眉题（caption-strong 语法）。 */
export const SECTION_TITLE_CLASS =
  "text-[11px] font-semibold uppercase tracking-[0.08em] text-muted-foreground";

/** 表单标签：17px 正文体系下的 13px 紧凑标签。 */
export const FIELD_LABEL_CLASS = "block text-[13px] font-medium tracking-[-0.01em] text-foreground";

/** 次级说明标签。 */
export const FIELD_HINT_LABEL_CLASS = "block text-[12px] tracking-[-0.01em] text-muted-foreground";

/** 文本输入 / 数字输入 / 下拉框：11px 圆角、hairline 边框、白底。 */
export const FIELD_CLASS =
  "h-9 w-full rounded-md border border-input bg-card px-3 text-[13px] tracking-[-0.01em] text-foreground transition-colors duration-150 placeholder:text-muted-foreground focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring";

/** 等宽字段名输入。 */
export const FIELD_MONO_CLASS =
  "h-9 w-full rounded-md border border-input bg-card px-3 font-mono text-[12px] text-foreground transition-colors duration-150 placeholder:text-muted-foreground focus-visible:outline-2 focus-visible:outline-offset-0 focus-visible:outline-ring";

/** 工具栏胶囊分组容器。 */
export const CAPSULE_GROUP_CLASS =
  "composer-controls flex items-center gap-0.5 rounded-full border border-foreground/[0.08] bg-card px-1 py-0.5";

/** 胶囊内圆形图标按钮。 */
export const CAPSULE_ICON_BUTTON_CLASS =
  "flex size-7 shrink-0 items-center justify-center rounded-full text-muted-foreground transition-[color,background-color,transform] duration-150 hover:bg-accent hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring active:scale-[0.94] motion-reduce:active:scale-100 disabled:pointer-events-none disabled:opacity-35";

/** 工具卡片：18px 圆角 + hairline。 */
export const CARD_CLASS = "rounded-lg border border-border bg-card";

export const SPLIT_MODES = [
  { value: "AUTO", label: "智能字段" },
  { value: "TABLE_CELLS", label: "表格框线" },
] as const;
