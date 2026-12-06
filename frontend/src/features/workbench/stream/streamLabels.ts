import type { StreamEvent } from "../api";

export const STREAM_EVENT_LABELS: Record<StreamEvent["type"], string> = {
  TEXT: "文本",
  IMAGE: "图片",
  LINE: "线条",
  PATH: "矢量路径",
  SHADING: "渐变",
  XOBJECT: "外部对象",
  ANNOTATION: "批注",
  WIDGET: "表单控件",
};
