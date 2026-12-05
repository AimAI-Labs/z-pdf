import type { ControlKind, LabelPosition, PagePreset, TextAlign, ControlOption } from "./types";

export const PAGE_PRESETS: PagePreset[] = [
  { id: "A4", label: "A4 (595 × 842 pt)", width: 595, height: 842 },
  { id: "A5", label: "A5 (420 × 595 pt)", width: 420, height: 595 },
  { id: "LETTER", label: "Letter (612 × 792 pt)", width: 612, height: 792 },
];

export interface ControlKindMeta {
  label: string;
  shortLabel: string;
  badgeClass: string;
}

export const CONTROL_KIND_META: Record<ControlKind, ControlKindMeta> = {
  TEXT: {
    label: "单行文本",
    shortLabel: "文本",
    badgeClass:
      "bg-sky-50 text-sky-700 border-sky-200 dark:bg-sky-500/15 dark:text-sky-200 dark:border-sky-400/30",
  },
  TEXTAREA: {
    label: "多行文本域",
    shortLabel: "多行",
    badgeClass:
      "bg-indigo-50 text-indigo-700 border-indigo-200 dark:bg-indigo-500/15 dark:text-indigo-200 dark:border-indigo-400/30",
  },
  DATE: {
    label: "日期输入",
    shortLabel: "日期",
    badgeClass:
      "bg-cyan-50 text-cyan-700 border-cyan-200 dark:bg-cyan-500/15 dark:text-cyan-200 dark:border-cyan-400/30",
  },
  CHECKBOX: {
    label: "复选框",
    shortLabel: "复选",
    badgeClass:
      "bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-200 dark:border-emerald-400/30",
  },
  RADIO: {
    label: "单选组",
    shortLabel: "单选",
    badgeClass:
      "bg-teal-50 text-teal-700 border-teal-200 dark:bg-teal-500/15 dark:text-teal-200 dark:border-teal-400/30",
  },
  SELECT: {
    label: "下拉选择",
    shortLabel: "下拉",
    badgeClass:
      "bg-violet-50 text-violet-700 border-violet-200 dark:bg-violet-500/15 dark:text-violet-200 dark:border-violet-400/30",
  },
  SIGNATURE: {
    label: "电子签章域",
    shortLabel: "签章",
    badgeClass:
      "bg-blue-50 text-blue-700 border-blue-200 dark:bg-blue-500/15 dark:text-blue-200 dark:border-blue-400/30",
  },
  LABEL: {
    label: "静态标题/文本",
    shortLabel: "标题",
    badgeClass:
      "bg-amber-50 text-amber-700 border-amber-200 dark:bg-amber-500/15 dark:text-amber-200 dark:border-amber-400/30",
  },
  DIVIDER: {
    label: "水平分隔线",
    shortLabel: "分隔线",
    badgeClass:
      "bg-zinc-100 text-zinc-700 border-zinc-200 dark:bg-zinc-500/15 dark:text-zinc-200 dark:border-zinc-400/30",
  },
  TABLE_BLOCK: {
    label: "表格区块",
    shortLabel: "区块",
    badgeClass:
      "bg-orange-50 text-orange-700 border-orange-200 dark:bg-orange-500/15 dark:text-orange-200 dark:border-orange-400/30",
  },
};

export interface PresetControlDefinition {
  key: string;
  title: string;
  description: string;
  name: string;
  label: string;
  kind: ControlKind;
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
}

export const PRESET_CONTROLS: PresetControlDefinition[] = [
  {
    key: "preset-title",
    title: "表单主标题",
    description: "居中大号加粗静态标题，用于文档顶部",
    name: "form_title",
    label: "表单标题",
    kind: "LABEL",
    width: 440,
    height: 32,
    defaultValue: "业务申请登记表",
    required: false,
    readOnly: true,
    fontSize: 18,
    bold: true,
    align: "CENTER",
    labelPosition: "NONE",
  },
  {
    key: "preset-section",
    title: "分组小标题",
    description: "左对齐分组标题，区分不同填报区块",
    name: "section_heading",
    label: "分组标题",
    kind: "LABEL",
    width: 240,
    height: 22,
    defaultValue: "一、基本信息",
    required: false,
    readOnly: true,
    fontSize: 12,
    bold: true,
    align: "LEFT",
    labelPosition: "NONE",
  },
  {
    key: "preset-divider",
    title: "水平分隔线",
    description: "用于区块间隔断的灰色水平细线",
    name: "divider_line",
    label: "分隔线",
    kind: "DIVIDER",
    width: 500,
    height: 12,
    required: false,
    readOnly: true,
    labelPosition: "NONE",
  },
  {
    key: "preset-text",
    title: "单行文本输入框",
    description: "带左侧标签的常规单行表单输入域",
    name: "applicant_name",
    label: "姓名",
    kind: "TEXT",
    width: 240,
    height: 26,
    defaultValue: "",
    required: false,
    readOnly: false,
    maxLength: 100,
    fontSize: 10.5,
    align: "LEFT",
    labelPosition: "LEFT",
    labelWidth: 64,
    placeholder: "请输入内容",
  },
  {
    key: "preset-textarea",
    title: "多行文本域",
    description: "带上方标签的多行备注或说明输入区",
    name: "remarks",
    label: "补充说明",
    kind: "TEXTAREA",
    width: 480,
    height: 84,
    defaultValue: "",
    required: false,
    readOnly: false,
    maxLength: 1000,
    fontSize: 10,
    align: "LEFT",
    labelPosition: "TOP",
    placeholder: "可换行输入多行内容",
  },
  {
    key: "preset-date",
    title: "日期输入框",
    description: "标准化日期字段，带左侧标签",
    name: "apply_date",
    label: "申请日期",
    kind: "DATE",
    width: 210,
    height: 26,
    defaultValue: "",
    required: false,
    readOnly: false,
    maxLength: 20,
    fontSize: 10.5,
    align: "LEFT",
    labelPosition: "LEFT",
    labelWidth: 68,
    placeholder: "YYYY-MM-DD",
  },
  {
    key: "preset-checkbox",
    title: "复选框",
    description: "独立勾选确认控件与右侧说明文字",
    name: "agree_terms",
    label: "确认条款",
    kind: "CHECKBOX",
    width: 220,
    height: 22,
    defaultValue: false,
    required: false,
    readOnly: false,
    fontSize: 10.5,
    labelPosition: "NONE",
    placeholder: "我已阅读并同意以上条款",
  },
  {
    key: "preset-radio",
    title: "单选按钮组",
    description: "多选一单选组，支持横向或纵向排布",
    name: "gender_choice",
    label: "性别",
    kind: "RADIO",
    width: 240,
    height: 26,
    defaultValue: "male",
    required: false,
    readOnly: false,
    fontSize: 10,
    labelPosition: "LEFT",
    labelWidth: 54,
    radioDirection: "horizontal",
    options: [
      { value: "male", label: "男" },
      { value: "female", label: "女" },
    ],
  },
  {
    key: "preset-select",
    title: "下拉选择框",
    description: "标准 AcroForm ComboBox 下拉列表",
    name: "department",
    label: "所属部门",
    kind: "SELECT",
    width: 240,
    height: 26,
    defaultValue: "tech",
    required: false,
    readOnly: false,
    fontSize: 10.5,
    labelPosition: "LEFT",
    labelWidth: 68,
    options: [
      { value: "tech", label: "研发中心" },
      { value: "ops", label: "运营中心" },
      { value: "hr", label: "人力资源部" },
    ],
  },
  {
    key: "preset-signature",
    title: "电子签章域",
    description: "标准 PDF 签名占位框，可直接供后续签章",
    name: "applicant_signature",
    label: "申请人签章",
    kind: "SIGNATURE",
    width: 170,
    height: 70,
    required: false,
    readOnly: false,
    fontSize: 10,
    labelPosition: "TOP",
    placeholder: "申请人签字 / 盖章处",
  },
];
