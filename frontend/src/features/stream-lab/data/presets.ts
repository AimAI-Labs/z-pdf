import { DICT_KEY_COMMENTS, STREAM_OP_COMMENTS } from "@/features/workbench/pdfStreamSyntax";

export interface StreamPreset {
  id: string;
  name: string;
  tagline: string;
  highlights: string[];
  code: string;
}

export const CONTENT_STREAM_PRESETS: readonly StreamPreset[] = [
  {
    id: "card-layout",
    name: "名片与红色印章",
    tagline: "完整体验坐标系、图形状态、路径构建/绘制与 BT/ET 文本块",
    highlights: ["re + B 矩形填充描边", "q/Q 隔离旋转红章", "BT/Tf/Td/Tj 文本排版"],
    code: `% 1. 绘制浅蓝底色与深灰边框的卡片
0.95 0.97 1 rg
0.18 0.25 0.35 RG
2 w
30 45 240 165 re
B

% 2. 卡片标题与正文文本
BT
  /F1 18 Tf
  0.11 0.11 0.12 rg
  48 178 Td
  (ZPDF Stream Lab) Tj
  /F1 11 Tf
  0.42 0.43 0.47 rg
  0 -24 Td
  (Coordinate Origin: Bottom-Left) Tj
ET

% 3. 分割线
0.78 0.82 0.88 RG
1 w
48 136 m
252 136 l
S

% 4. 用 q/Q 局部旋转盖章，不污染后续绘制
q
  0.966 0.259 -0.259 0.966 255 95 cm
  0.84 0.12 0.16 RG
  2.4 w
  -44 -20 88 40 re
  S
  BT
    /F1 12 Tf
    0.84 0.12 0.16 rg
    -30 -4 Td
    (APPROVED) Tj
  ET
Q`,
  },
  {
    id: "stack-isolation",
    name: "q / Q 状态栈隔离对比",
    tagline: "验证 q/Q 为什么是 PDF 最重要的防状态污染机制",
    highlights: ["q 保存 CTM/颜色/线宽", "cm 局部平移旋转", "Q 弹栈精准复位"],
    code: `% 左侧：使用 q/Q 保护局部变换
q
  0.866 0.5 -0.5 0.866 95 95 cm
  0 0.4 0.8 RG
  0.88 0.94 1 rg
  3 w
  0 0 80 55 re
  B
Q

% 如果上面没有配对 Q，这里的矩形也会歪斜并变蓝！
0.15 0.16 0.18 RG
0.94 0.94 0.96 rg
1.5 w
205 95 95 65 re
B

BT
  /F1 11 Tf
  0.15 0.16 0.18 rg
  214 123 Td
  (Unaffected!) Tj
ET`,
  },
  {
    id: "winding-rules",
    name: "非零 f vs 奇偶 f*",
    tagline: "完全相同的五角星交叉路径，只差一个星号带来的镂空差异",
    highlights: ["m / l 手工折线路径", "f 非零环绕填满中心", "f* 奇偶规则交叉镂空"],
    code: `% 左侧五角星：f（非零环绕规则，中心同向重叠亦填满）
0 0.4 0.8 rg
0.08 0.22 0.42 RG
1.5 w
105 205 m
138 92 l
50 162 l
160 162 l
72 92 l
h
B

% 右侧同款五角星：B*（先用奇偶规则 f* 填充再描边，中间交叉区镂空）
0.86 0.24 0.24 rg
0.45 0.1 0.12 RG
1.5 w
255 205 m
288 92 l
200 162 l
310 162 l
222 92 l
h
B*

BT
  /F1 11 Tf
  0.2 0.2 0.24 rg
  72 62 Td
  (Non-Zero: B) Tj
  152 0 Td
  (Even-Odd: B*) Tj
ET`,
  },
  {
    id: "clipping-mask",
    name: "W n 裁剪区遮罩",
    tagline: "W 只标记裁剪规则，必须配合 n/S/f 路径终止符才会激活",
    highlights: ["W n 提交裁剪区", "超越边界的条纹自动裁掉", "Q 弹栈立即解除裁剪"],
    code: `% 进入局部状态块（裁剪区随 Q 退出而失效）
q
  % 构建六边形路径并执行 W n 成为裁剪区
  180 215 m
  250 175 l
  250 95 l
  180 55 l
  110 95 l
  110 175 l
  h
  W
  n

  % 在裁剪区内画斜向彩条，超出六边形部分自动不可见
  0.94 0.96 1 rg
  60 40 240 190 re
  f

  0 0.4 0.8 RG
  14 w
  70 65 m 290 195 l S
  0.18 0.62 0.92 RG
  70 110 m 290 240 l S
  0.86 0.25 0.28 RG
  70 20 m 290 150 l S

  BT
    /F1 16 Tf
    0.1 0.12 0.16 rg
    118 128 Td
    (CLIPPED AREA) Tj
  ET
Q

% Q 已恢复裁剪区，外框提示文本正常显示在底部
BT
  /F1 11 Tf
  0.4 0.42 0.46 rg
  82 26 Td
  (Outside Q: Clipping mask has been popped!) Tj
ET`,
  },
  {
    id: "text-kerning",
    name: "文本矩阵与 TJ 字距",
    tagline: "观察 Td 相对换行、Tm 斜切缩放与 TJ 千分偏移",
    highlights: ["Td 相对行移动", "Tm 绝对矩阵斜切", "TJ 正值收紧 / 负值拉开"],
    code: `% 1. 标准文本行与 Td 相对换行
BT
  /F1 16 Tf
  0.11 0.11 0.12 rg
  36 205 Td
  (Normal Td Line 1) Tj
  0 -24 Td
  (Relative Td Line 2) Tj
ET

% 2. TJ 数组字距微调：正值向左侧收缩，负值向右拉开
BT
  /F1 22 Tf
  0 0.4 0.8 rg
  36 130 Td
  [(Z) 120 (P) -180 (D) -180 (F)] TJ
ET

% 3. 使用 Tm 绝对文本矩阵实现水平斜切与放大
BT
  /F1 16 Tf
  0.84 0.18 0.22 rg
  1.15 0 0.38 1.15 36 68 Tm
  (Skewed via Tm Matrix) Tj
ET`,
  },
];

export type ReferenceCategory =
  | "all"
  | "graphics-state"
  | "path-build"
  | "path-paint"
  | "text"
  | "color"
  | "xobject-marked"
  | "dict-key";

export interface ReferenceItem {
  id: string;
  token: string;
  category: Exclude<ReferenceCategory, "all">;
  categoryLabel: string;
  syntax: string;
  description: string;
  demoSnippet?: string;
}

const OPERATOR_DEFS: Array<{
  op: string;
  category: Exclude<ReferenceCategory, "all" | "dict-key">;
  categoryLabel: string;
  syntax: string;
  demoSnippet?: string;
}> = [
  {
    op: "q",
    category: "graphics-state",
    categoryLabel: "图形状态",
    syntax: "q",
    demoSnippet: `q\n  0 0.4 0.8 rg\n  40 90 90 90 re f\nQ\n190 90 90 90 re f`,
  },
  {
    op: "Q",
    category: "graphics-state",
    categoryLabel: "图形状态",
    syntax: "Q",
  },
  {
    op: "cm",
    category: "graphics-state",
    categoryLabel: "图形状态",
    syntax: "a b c d e f cm",
    demoSnippet: `q\n  0.866 0.5 -0.5 0.866 150 90 cm\n  0 0.4 0.8 RG 2 w\n  0 0 110 65 re S\nQ`,
  },
  {
    op: "w",
    category: "graphics-state",
    categoryLabel: "图形状态",
    syntax: "lineWidth w",
    demoSnippet: `1 w 40 180 m 300 180 l S\n6 w 40 130 m 300 130 l S\n12 w 40 80 m 300 80 l S`,
  },
  {
    op: "J",
    category: "graphics-state",
    categoryLabel: "图形状态",
    syntax: "lineCap J",
    demoSnippet: `12 w\n0 J 60 180 m 280 180 l S\n1 J 60 130 m 280 130 l S\n2 J 60 80 m 280 80 l S`,
  },
  {
    op: "j",
    category: "graphics-state",
    categoryLabel: "图形状态",
    syntax: "lineJoin j",
    demoSnippet: `10 w\n0 j 50 70 m 90 190 l 130 70 l S\n1 j 150 70 m 190 190 l 230 70 l S\n2 j 250 70 m 290 190 l 330 70 l S`,
  },
  {
    op: "d",
    category: "graphics-state",
    categoryLabel: "图形状态",
    syntax: "[dashArray] phase d",
    demoSnippet: `3 w\n[12 6] 0 d 40 165 m 310 165 l S\n[4 4 14 4] 0 d 40 115 m 310 115 l S\n[] 0 d 40 65 m 310 65 l S`,
  },
  {
    op: "m",
    category: "path-build",
    categoryLabel: "路径构建",
    syntax: "x y m",
    demoSnippet: `2 w 0 0.4 0.8 RG\n60 70 m 180 200 l 300 70 l h S`,
  },
  {
    op: "l",
    category: "path-build",
    categoryLabel: "路径构建",
    syntax: "x y l",
  },
  {
    op: "c",
    category: "path-build",
    categoryLabel: "路径构建",
    syntax: "x1 y1 x2 y2 x3 y3 c",
    demoSnippet: `3 w 0 0.4 0.8 RG\n40 80 m\n120 240 240 20 320 180 c\nS`,
  },
  {
    op: "v",
    category: "path-build",
    categoryLabel: "路径构建",
    syntax: "x2 y2 x3 y3 v",
  },
  {
    op: "y",
    category: "path-build",
    categoryLabel: "路径构建",
    syntax: "x1 y1 x3 y3 y",
  },
  {
    op: "h",
    category: "path-build",
    categoryLabel: "路径构建",
    syntax: "h",
  },
  {
    op: "re",
    category: "path-build",
    categoryLabel: "路径构建",
    syntax: "x y width height re",
    demoSnippet: `0.9 0.95 1 rg 0 0.4 0.8 RG 2 w\n70 65 220 130 re B`,
  },
  {
    op: "S",
    category: "path-paint",
    categoryLabel: "绘制与裁剪",
    syntax: "S",
  },
  {
    op: "s",
    category: "path-paint",
    categoryLabel: "绘制与裁剪",
    syntax: "s",
    demoSnippet: `2 w 0.85 0.2 0.2 RG\n90 80 m 180 200 l 270 80 l s`,
  },
  {
    op: "f",
    category: "path-paint",
    categoryLabel: "绘制与裁剪",
    syntax: "f",
  },
  {
    op: "f*",
    category: "path-paint",
    categoryLabel: "绘制与裁剪",
    syntax: "f*",
    demoSnippet: `0 0.4 0.8 rg\n180 215 m 225 75 l 105 160 l 255 160 l 135 75 l h f*`,
  },
  {
    op: "B",
    category: "path-paint",
    categoryLabel: "绘制与裁剪",
    syntax: "B",
  },
  {
    op: "B*",
    category: "path-paint",
    categoryLabel: "绘制与裁剪",
    syntax: "B*",
  },
  {
    op: "n",
    category: "path-paint",
    categoryLabel: "绘制与裁剪",
    syntax: "n",
  },
  {
    op: "W",
    category: "path-paint",
    categoryLabel: "绘制与裁剪",
    syntax: "W",
    demoSnippet: `q\n  95 75 170 110 re W n\n  0 0.4 0.8 rg 40 40 280 180 re f\n  1 1 1 rg BT /F1 20 Tf 80 120 Td (CLIPPED TEXT) Tj ET\nQ`,
  },
  {
    op: "W*",
    category: "path-paint",
    categoryLabel: "绘制与裁剪",
    syntax: "W*",
  },
  {
    op: "BT",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "BT ... ET",
    demoSnippet: `BT\n  /F1 18 Tf\n  0.1 0.1 0.12 rg\n  50 150 Td\n  (Hello PDF Text!) Tj\nET`,
  },
  {
    op: "ET",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "ET",
  },
  {
    op: "Tf",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "/FontName fontSize Tf",
  },
  {
    op: "Td",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "tx ty Td",
  },
  {
    op: "TD",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "tx ty TD",
    demoSnippet: `BT\n  /F1 14 Tf\n  45 180 Td (First Line) Tj\n  0 -28 TD (Second Line via TD) Tj\n  T* (Third Line via T*) Tj\nET`,
  },
  {
    op: "Tm",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "a b c d e f Tm",
    demoSnippet: `BT\n  /F1 16 Tf\n  1 0.25 0 1 60 110 Tm\n  (Rotated / Skewed Tm) Tj\nET`,
  },
  {
    op: "T*",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "T*",
  },
  {
    op: "TL",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "leading TL",
  },
  {
    op: "Tc",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "charSpace Tc",
    demoSnippet: `BT\n  /F1 16 Tf\n  4 Tc\n  45 130 Td (SPACED OUT) Tj\nET`,
  },
  {
    op: "Tr",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "renderMode Tr",
    demoSnippet: `BT\n  /F1 26 Tf\n  0 0.4 0.8 RG 1.2 w\n  1 Tr\n  55 120 Td (STROKE TEXT) Tj\nET`,
  },
  {
    op: "Tj",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "(text) Tj",
  },
  {
    op: "TJ",
    category: "text",
    categoryLabel: "文本排版",
    syntax: "[(str) offset ...] TJ",
    demoSnippet: `BT\n  /F1 20 Tf\n  0 0.4 0.8 rg\n  60 125 Td [(A) -200 (B) 120 (C)] TJ\nET`,
  },
  {
    op: "rg",
    category: "color",
    categoryLabel: "色彩空间",
    syntax: "r g b rg",
    demoSnippet: `0.95 0.32 0.26 rg 50 90 80 80 re f\n0.15 0.52 0.92 rg 150 90 80 80 re f\n0.16 0.68 0.45 rg 250 90 80 80 re f`,
  },
  {
    op: "RG",
    category: "color",
    categoryLabel: "色彩空间",
    syntax: "r g b RG",
  },
  {
    op: "g",
    category: "color",
    categoryLabel: "色彩空间",
    syntax: "gray g",
  },
  {
    op: "G",
    category: "color",
    categoryLabel: "色彩空间",
    syntax: "gray G",
  },
  {
    op: "k",
    category: "color",
    categoryLabel: "色彩空间",
    syntax: "c m y k k",
    demoSnippet: `0.85 0.1 0 0 k 60 90 100 80 re f\n0 0.85 0.25 0 k 190 90 100 80 re f`,
  },
  {
    op: "K",
    category: "color",
    categoryLabel: "色彩空间",
    syntax: "c m y k K",
  },
  {
    op: "Do",
    category: "xobject-marked",
    categoryLabel: "外部对象与标记",
    syntax: "/XObjectName Do",
  },
  {
    op: "sh",
    category: "xobject-marked",
    categoryLabel: "外部对象与标记",
    syntax: "/ShadingName sh",
  },
  {
    op: "gs",
    category: "xobject-marked",
    categoryLabel: "外部对象与标记",
    syntax: "/ExtGStateName gs",
  },
  {
    op: "BMC",
    category: "xobject-marked",
    categoryLabel: "外部对象与标记",
    syntax: "/Tag BMC ... EMC",
  },
  {
    op: "BDC",
    category: "xobject-marked",
    categoryLabel: "外部对象与标记",
    syntax: "/Tag <<props>> BDC ... EMC",
  },
  {
    op: "EMC",
    category: "xobject-marked",
    categoryLabel: "外部对象与标记",
    syntax: "EMC",
  },
];

export const OPERATOR_REFERENCE_ITEMS: readonly ReferenceItem[] = OPERATOR_DEFS.map((def) => ({
  id: `op-${def.op}`,
  token: def.op,
  category: def.category,
  categoryLabel: def.categoryLabel,
  syntax: def.syntax,
  description: STREAM_OP_COMMENTS[def.op] ?? "",
  demoSnippet: def.demoSnippet,
}));

export const DICT_KEY_REFERENCE_ITEMS: readonly ReferenceItem[] = Object.entries(
  DICT_KEY_COMMENTS,
).map(([key, desc]) => ({
  id: `dict-${key.slice(1)}`,
  token: key,
  category: "dict-key",
  categoryLabel: "COS 字典键",
  syntax: `${key} <value>`,
  description: desc,
}));

export const ALL_REFERENCE_ITEMS: readonly ReferenceItem[] = [
  ...OPERATOR_REFERENCE_ITEMS,
  ...DICT_KEY_REFERENCE_ITEMS,
];
