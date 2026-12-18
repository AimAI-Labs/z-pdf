export const FONT_OPTIONS = [
  { value: "DEFAULT", label: "默认字体", css: "var(--font-sans)" },
  { value: "FANGSONG", label: "仿宋（朱雀）", css: '"Zhuque Fangsong", FangSong, serif' },
  { value: "KAITI", label: "楷体（霞鹜文楷）", css: '"LXGW WenKai GB Lite", KaiTi, serif' },
  {
    value: "XIAOBIAOSONG",
    label: "小标宋",
    css: '"方正小标宋简体", "FZXiaoBiaoSong-B05S", STSong, serif',
  },
  { value: "SONG", label: "宋体", css: 'SimSun, STSong, "Songti SC", serif' },
  { value: "HEI", label: "黑体", css: 'SimHei, "PingFang SC", "Microsoft YaHei", sans-serif' },
  { value: "ZHONGSONG", label: "华文中宋", css: 'STZhongsong, "华文中宋", STSong, serif' },
  { value: "YAHEI", label: "微软雅黑", css: '"Microsoft YaHei", "PingFang SC", sans-serif' },
  { value: "HELVETICA", label: "Helvetica", css: "Helvetica, Arial, sans-serif" },
  { value: "TIMES", label: "Times Roman", css: '"Times New Roman", Times, serif' },
  { value: "COURIER", label: "Courier", css: '"Courier New", Courier, monospace' },
] as const;

export type FontFamily = (typeof FONT_OPTIONS)[number]["value"];

export function fontStack(family?: FontFamily) {
  return FONT_OPTIONS.find((option) => option.value === family)?.css;
}
