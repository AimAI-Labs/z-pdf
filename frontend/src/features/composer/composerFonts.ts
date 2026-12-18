export const FONT_OPTIONS = [
  { value: "DEFAULT", label: "默认字体", css: "var(--font-sans)" },
  { value: "SONG", label: "宋体", css: 'SimSun, STSong, "Songti SC", serif' },
  { value: "HEI", label: "黑体", css: 'SimHei, "PingFang SC", "Microsoft YaHei", sans-serif' },
  { value: "HELVETICA", label: "Helvetica", css: "Helvetica, Arial, sans-serif" },
  { value: "TIMES", label: "Times Roman", css: '"Times New Roman", Times, serif' },
  { value: "COURIER", label: "Courier", css: '"Courier New", Courier, monospace' },
] as const;

export type FontFamily = (typeof FONT_OPTIONS)[number]["value"];

export function fontStack(family?: FontFamily) {
  return FONT_OPTIONS.find((option) => option.value === family)?.css;
}
