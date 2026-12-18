import type { FontFamily } from "./composerFonts";

export type ControlKind =
  | "TEXT"
  | "TEXTAREA"
  | "CHECKBOX"
  | "RADIO"
  | "SELECT"
  | "DATE"
  | "SIGNATURE"
  | "LABEL"
  | "DIVIDER"
  | "TABLE_BLOCK";

export type LabelPosition = "NONE" | "TOP" | "LEFT";

export type TextAlign = "LEFT" | "CENTER" | "RIGHT";

export type ParseSource = "ACROFORM" | "XFA" | "LAYOUT_INFERRED" | "TABLE_CELLS" | "IMAGE_ONLY";

export type ParseMode = "AUTO" | "TABLE_CELLS";

export interface ControlOption {
  value: string;
  label: string;
}

export interface BlockText {
  text: string;
  x: number;
  y: number;
  width: number;
  height: number;
  fontFamily?: FontFamily;
  fontSize: number;
  bold: boolean;
  align?: TextAlign;
}

export interface BlockField {
  name: string;
  label: string;
  kind: ControlKind;
  x: number;
  y: number;
  width: number;
  height: number;
  defaultValue?: string | boolean;
  fontSize?: number;
  placeholder?: string;
}

export interface BlockLine {
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  lineWidth?: number;
}

export interface ProjectFolder {
  id: string;
  name: string;
  description?: string;
  createdAt: number;
  updatedAt: number;
}

/**
 * IndexedDB 持久化的可复用控件结构（仅保存结构化元数据，不保存 PDF 二进制与屏幕像素）。
 */
export interface SavedControl {
  id: string;
  folderId: string;
  name: string;
  label: string;
  kind: ControlKind;
  /** 建议默认宽（PDF pt） */
  width: number;
  /** 建议默认高（PDF pt） */
  height: number;
  /** 导入自模板时的原页面 X 坐标（pt），用于还原拼装 */
  templateX?: number;
  /** 导入自模板时的原页面 Y 坐标（pt，左上角原点） */
  templateY?: number;
  /** 导入自模板时的页码（1-based） */
  templatePage?: number;
  defaultValue?: string | boolean;
  required: boolean;
  readOnly: boolean;
  maxLength?: number;
  fontFamily?: FontFamily;
  fontSize?: number;
  bold?: boolean;
  align?: TextAlign;
  labelPosition?: LabelPosition;
  labelWidth?: number;
  options?: ControlOption[];
  radioDirection?: "horizontal" | "vertical";
  placeholder?: string;
  borderWidth?: number;
  blockTexts?: BlockText[];
  blockFields?: BlockField[];
  blockLines?: BlockLine[];
  sourceTemplate?: string;
  createdAt: number;
  updatedAt: number;
}

/**
 * 画布中的控件实例，坐标与尺寸均为 PDF 点（pt，左上角原点）。
 */
export interface CanvasControl {
  instanceId: string;
  sourceId?: string;
  name: string;
  label: string;
  kind: ControlKind;
  x: number;
  y: number;
  width: number;
  height: number;
  defaultValue?: string | boolean;
  required: boolean;
  readOnly: boolean;
  maxLength?: number;
  fontFamily?: FontFamily;
  fontSize?: number;
  bold?: boolean;
  align?: TextAlign;
  labelPosition?: LabelPosition;
  labelWidth?: number;
  options?: ControlOption[];
  radioDirection?: "horizontal" | "vertical";
  placeholder?: string;
  borderWidth?: number;
  blockTexts?: BlockText[];
  blockFields?: BlockField[];
  blockLines?: BlockLine[];
}

export type ControlSize = Pick<CanvasControl, "width" | "height">;

export interface CanvasPage {
  id: string;
  width: number;
  height: number;
  items: CanvasControl[];
}

export interface PagePreset {
  id: "A4" | "A5" | "LETTER";
  label: string;
  width: number;
  height: number;
}

export interface ParsedPdfControl {
  tempId: string;
  name: string;
  label: string;
  kind: ControlKind;
  pageNumber: number;
  x: number;
  y: number;
  width: number;
  height: number;
  defaultValue?: string | boolean;
  required: boolean;
  readOnly: boolean;
  maxLength?: number;
  fontSize?: number;
  bold?: boolean;
  align?: TextAlign;
  labelPosition?: LabelPosition;
  labelWidth?: number;
  options?: ControlOption[];
  radioDirection?: "horizontal" | "vertical";
  placeholder?: string;
  borderWidth?: number;
  blockTexts?: BlockText[];
  blockFields?: BlockField[];
  blockLines?: BlockLine[];
}

export interface ParsedPdfTemplate {
  filename: string;
  source: ParseSource;
  pageCount: number;
  pages: { pageNumber: number; width: number; height: number }[];
  controls: ParsedPdfControl[];
  notice?: string;
  tableCells?: Pick<ParsedPdfTemplate, "pages" | "controls">;
}

export interface ComposeExportRequest {
  filename: string;
  pages: {
    width: number;
    height: number;
    items: Omit<CanvasControl, "instanceId" | "sourceId">[];
  }[];
}
