export const MAX_FORMAT_STREAM_CHARS = 1_500_000;

export const PDF_STRUCTURE_COMMENTS: ReadonlyArray<readonly [RegExp, string]> = [
  [/^%PDF-\d+\.\d+$/, "PDF 文件头及声明版本"],
  [/^\d+[ \t]+\d+[ \t]+obj\b/, "间接对象开始，前两个数字是对象号与生成号"],
  [/^endobj$/, "间接对象结束"],
  [/^stream$/, "原始流数据开始，编码方式见对象字典中的 /Filter"],
  [/^endstream$/, "原始流数据结束"],
  [/^xref$/, "交叉引用表，记录对象的文件位置"],
  [/^trailer\b/, "文件尾字典，提供根对象与上一版交叉引用等入口"],
  [/^startxref$/, "下一行是本次修订的交叉引用字节偏移"],
  [/^%%EOF$/, "当前 PDF 修订结束"],
];

export const DICT_KEY_COMMENTS: Record<string, string> = {
  "/Type": "对象类型标识",
  "/Subtype": "对象子类型",
  "/Root": "指向 Catalog 文档根对象",
  "/Info": "指向文档元数据字典",
  "/Size": "交叉引用表中的对象总数",
  "/Prev": "上一修订版本交叉引用偏移",
  "/W": "交叉引用流各字段字节宽度 [类型 偏移/对象号 索引/生成号]",
  "/Index": "交叉引用流包含的对象号分段 [起始号 数量 ...]",
  "/XRefStm": "混合交叉引用模式下关联交叉引用流偏移",
  "/Encrypt": "指向文档加密字典",
  "/Pages": "指向页面树根节点",
  "/Count": "节点包含的页面数量",
  "/Kids": "子页面或子字段对象列表",
  "/Parent": "指向父级节点对象",
  "/MediaBox": "物理页面边界框 [x1 y1 x2 y2]",
  "/CropBox": "页面裁切可视区域 [x1 y1 x2 y2]",
  "/Rotate": "页面顺时针旋转角度（度）",
  "/Resources": "页面或表单可用资源字典",
  "/Font": "字体资源映射",
  "/XObject": "外部图形/图像/表单对象映射",
  "/ExtGState": "扩展图形状态（透明度等）映射",
  "/ColorSpace": "色彩空间定义或映射",
  "/Width": "图像像素宽度",
  "/Height": "图像像素高度",
  "/BitsPerComponent": "图像每颜色分量位深",
  "/ProcSet": "兼容旧规范的过程集声明",
  "/Contents": "页面内容流或签名 CMS 二进制载荷",
  "/Length": "数据流字节长度",
  "/Filter": "流解码过滤器或签名处理器名称",
  "/DecodeParms": "流过滤器解码参数",
  "/Decode": "图像采样值解码映射数组",
  "/Annots": "页面批注与表单控件数组",
  "/Rect": "批注/控件在页面上的矩形位置",
  "/AP": "外观流字典（/N 正常 /R 悬停 /D 按下）",
  "/AS": "当前激活的外观状态名称",
  "/FT": "表单域类型（/Tx 文本 /Btn 按钮 /Ch 选项 /Sig 签名）",
  "/T": "表单字段名称",
  "/V": "字段当前值或指向签名字典",
  "/Ff": "字段标志位掩码（只读、必填等）",
  "/F": "批注显示标志位掩码（打印、隐藏等）",
  "/AcroForm": "文档级表单定义字典",
  "/Fields": "顶层表单域列表",
  "/SigFlags": "签名标志位（1=存在签名，2=仅允许增量保存）",
  "/DR": "表单默认资源字典",
  "/DA": "默认外观字符串（字体、字号与颜色）",
  "/SubFilter": "数字签名编码子类型（如 adbe.pkcs7.detached）",
  "/ByteRange": "签名字节覆盖范围 [偏移1 长度1 偏移2 长度2]",
  "/M": "签名者声明时间或批注修改时间",
  "/Name": "签署人名称或对象标识",
  "/Reason": "签署原因",
  "/Location": "签署地点",
  "/ContactInfo": "签署方联系方式",
  "/Reference": "签名变换方法与 DocMDP 权限引用",
  "/Perms": "文档认证/使用权签名权限字典",
  "/DocMDP": "认证签名允许的后续修改权限",
  "/DSS": "文档安全存储（LTV 证书/OCSP/CRL）",
  "/XFA": "XML 表单架构（XFA）数据包或流数组",
  "/BBox": "Form XObject 本地坐标边界框",
  "/Matrix": "Form XObject 到用户空间的仿射变换矩阵",
  "/FormType": "Form XObject 规范版本（通常为 1）",
  "/Producer": "生成此 PDF 的工具/库名称",
  "/Creator": "原始创作应用程序",
  "/CreationDate": "文档创建时间",
  "/ModDate": "文档最后修改时间",
  "/StructTreeRoot": "逻辑结构树（Tagged PDF）根节点",
  "/MarkInfo": "标签化 PDF 标记信息",
  "/OCProperties": "可选内容图层（OCG）配置",
  "/ID": "文档唯一文件标识符 [永久ID 修订ID]",
  "/P": "关联页面对象引用",
  "/MK": "控件外观特征字典（边框色、背景色、标题等）",
  "/BS": "边框样式字典（线宽、虚线、样式）",
  "/Border": "旧版批注边框样式数组",
  "/Opt": "列表框/组合框可选项或单选框导出值列表",
  "/DV": "表单字段默认值",
  "/TU": "字段无障碍提示名称（Tooltip）",
  "/TM": "字段映射名称",
  "/Q": "文本对齐方式（0=左对齐 1=居中 2=右对齐）",
  "/MaxLen": "文本字段最大允许字符数",
  "/H": "按钮点击高亮模式（/N /I /O /P）",
  "/C": "批注或背景颜色分量数组",
  "/CA": "批注或签章不透明度（0..1）",
  "/Subj": "批注主题或图章分类名称",
  "/NM": "批注唯一名称标识",
  "/Prop_Build": "签名生成应用与安全处理器构建信息",
  "/N": "正常态（Normal）外观流或状态字典",
  "/R": "悬停态（Rollover）外观流或状态字典",
  "/D": "按下态（Down）外观流或状态字典",
  "/Lock": "签名域锁定规则字典（签后只读字段控制）",
  "/SV": "签名域种子值（Seed Value）约束字典",
};

export const STREAM_OP_COMMENTS: Record<string, string> = {
  q: "保存当前图形状态入栈",
  Q: "恢复栈顶图形状态",
  cm: "拼接当前变换矩阵 [a b c d e f]",
  w: "设置描边线宽",
  J: "设置端点样式（0=平头 1=圆头 2=方头）",
  j: "设置连接处样式（0=尖角 1=圆角 2=斜角）",
  M: "设置斜接限制（Miter Limit）",
  d: "设置虚线样式与相位",
  ri: "设置渲染意图（Rendering Intent）",
  i: "设置曲线平坦度公差",
  gs: "应用指定名称的扩展图形状态 /ExtGState",
  m: "路径起点移动到 (x, y)",
  l: "从当前点画直线段到 (x, y)",
  c: "绘制三次贝塞尔曲线（两控制点 + 终点）",
  v: "绘制三次贝塞尔曲线（首控制点重合）",
  y: "绘制三次贝塞尔曲线（末控制点重合）",
  h: "闭合当前子路径（连接回起点）",
  re: "添加矩形子路径 (x, y, w, h)",
  S: "描边绘制当前路径",
  s: "闭合当前子路径并描边",
  f: "使用非零环绕规则填充路径",
  F: "使用非零环绕规则填充路径（旧操作符）",
  "f*": "使用奇偶规则填充路径",
  B: "先填充后描边（非零规则）",
  "B*": "先填充后描边（奇偶规则）",
  b: "闭合并填充后描边（非零规则）",
  "b*": "闭合并填充后描边（奇偶规则）",
  n: "结束路径不填充不描边（常与裁剪配合）",
  W: "将当前路径设为裁剪区（非零规则）",
  "W*": "将当前路径设为裁剪区（奇偶规则）",
  BT: "开始文本对象块",
  ET: "结束文本对象块",
  Tc: "设置字符间距",
  Tw: "设置单词间距",
  Tz: "设置文本水平缩放百分比",
  TL: "设置文本行距（Leading）",
  Tf: "设置字体与字号",
  Tr: "设置文本渲染模式（0=填充 1=描边 3=不可见等）",
  Ts: "设置文本基线垂直偏移（上下标）",
  Td: "移动文本位置偏移 (tx, ty)",
  TD: "移动文本位置并同步更新行距",
  Tm: "设置文本矩阵与文本行矩阵 [a b c d e f]",
  "T*": "换行移动到下一文本行起点",
  Tj: "绘制文本字符串",
  TJ: "按字距微调数组绘制文本",
  "'": "换行并绘制文本字符串",
  '"': "设置词/字间距、换行并绘制文本",
  CS: "设置描边色彩空间",
  cs: "设置填充色彩空间",
  SC: "设置描边颜色分量",
  SCN: "设置描边颜色（含 Pattern/ICCBased）",
  sc: "设置填充颜色分量",
  scn: "设置填充颜色（含 Pattern/ICCBased）",
  G: "设置描边灰度值 [0..1]",
  g: "设置填充灰度值 [0..1]",
  RG: "设置描边 RGB 颜色 [r g b]",
  rg: "设置填充 RGB 颜色 [r g b]",
  K: "设置描边 CMYK 颜色 [c m y k]",
  k: "设置填充 CMYK 颜色 [c m y k]",
  sh: "绘制平滑渐变着色 /Shading",
  Do: "绘制外部资源 /XObject（图像或 Form 表单）",
  MP: "定义无属性标记内容点",
  DP: "定义带属性字典的标记内容点",
  BMC: "开始无属性标记内容序列",
  BDC: "开始带属性标记内容序列（如结构/OCG）",
  EMC: "结束标记内容序列",
  BX: "开始兼容性区段（忽略未知操作符）",
  EX: "结束兼容性区段",
  BI: "开始内嵌图像字典",
  ID: "开始内嵌图像原始像素数据",
  EI: "结束内嵌图像",
};

const OPEN_BLOCK_OPS = new Set(["q", "BT", "BMC", "BDC", "BX"]);
const CLOSE_BLOCK_OPS = new Set(["Q", "ET", "EMC", "EX"]);

export function findStructureComment(trimmedLine: string): string | undefined {
  return PDF_STRUCTURE_COMMENTS.find(([pattern]) => pattern.test(trimmedLine))?.[1];
}

export function annotateDictionaryLine(line: string): string {
  if (line.includes(" % ")) return line;
  const match = line.match(/^(\s*)(\/[A-Za-z0-9_.+-]+)\b/);
  if (!match) return line;
  const key = match[2];
  if (!key) return line;
  const hint = DICT_KEY_COMMENTS[key];
  if (!hint) return line;
  return `${line} % ${hint}`;
}

export function isDelimiterChar(code: number): boolean {
  // ( ) < > [ ] { } / %
  return (
    code === 0x28 ||
    code === 0x29 ||
    code === 0x3c ||
    code === 0x3e ||
    code === 0x5b ||
    code === 0x5d ||
    code === 0x7b ||
    code === 0x7d ||
    code === 0x2f ||
    code === 0x25
  );
}

export function isWhitespaceChar(code: number): boolean {
  return (
    code === 0x20 ||
    code === 0x09 ||
    code === 0x0a ||
    code === 0x0d ||
    code === 0x0c ||
    code === 0x00
  );
}

export function readBalancedParenString(src: string, start: number): number {
  let depth = 1;
  let i = start + 1;
  while (i < src.length && depth > 0) {
    const ch = src.charCodeAt(i);
    if (ch === 0x5c) {
      i += 2;
      continue;
    }
    if (ch === 0x28) depth += 1;
    else if (ch === 0x29) depth -= 1;
    i += 1;
  }
  return i;
}

export function readAngleToken(src: string, start: number): number {
  if (src.charCodeAt(start + 1) === 0x3c) {
    let depth = 1;
    let i = start + 2;
    while (i < src.length && depth > 0) {
      const ch = src.charCodeAt(i);
      if (ch === 0x28) {
        i = readBalancedParenString(src, i);
        continue;
      }
      if (ch === 0x3c && src.charCodeAt(i + 1) === 0x3c) {
        depth += 1;
        i += 2;
        continue;
      }
      if (ch === 0x3e && src.charCodeAt(i + 1) === 0x3e) {
        depth -= 1;
        i += 2;
        continue;
      }
      i += 1;
    }
    return i;
  }
  let i = start + 1;
  while (i < src.length && src.charCodeAt(i) !== 0x3e) {
    i += 1;
  }
  return Math.min(src.length, i + 1);
}

export function readBracketArray(src: string, start: number): number {
  let depth = 1;
  let i = start + 1;
  while (i < src.length && depth > 0) {
    const ch = src.charCodeAt(i);
    if (ch === 0x28) {
      i = readBalancedParenString(src, i);
      continue;
    }
    if (ch === 0x5b) depth += 1;
    else if (ch === 0x5d) depth -= 1;
    i += 1;
  }
  return i;
}

function isPdfNumberOrBoolOrNull(token: string): boolean {
  if (token === "true" || token === "false" || token === "null") return true;
  return /^[+-]?(?:\d+\.?\d*|\.\d+)$/.test(token);
}

function findInlineImageEnd(src: string, idEndIndex: number): number {
  let i = idEndIndex + 1;
  while (i + 2 < src.length) {
    if (
      isWhitespaceChar(src.charCodeAt(i)) &&
      src.charCodeAt(i + 1) === 0x45 && // E
      src.charCodeAt(i + 2) === 0x49 && // I
      (i + 3 >= src.length ||
        isWhitespaceChar(src.charCodeAt(i + 3)) ||
        isDelimiterChar(src.charCodeAt(i + 3)))
    ) {
      return i + 3;
    }
    i += 1;
  }
  return src.length;
}

function formatContentStreamStructured(body: string, annotated: boolean): string {
  const lines: string[] = [];
  let operands: string[] = [];
  let i = 0;
  let inInlineImageDict = false;
  let indent = 0;

  const pushIndented = (text: string) => {
    const prefix = indent > 0 ? "  ".repeat(indent) : "";
    lines.push(`${prefix}${text}`);
  };

  while (i < body.length) {
    const ch = body.charCodeAt(i);
    if (isWhitespaceChar(ch)) {
      i += 1;
      continue;
    }

    if (ch === 0x25) {
      let end = i + 1;
      while (end < body.length && body.charCodeAt(end) !== 0x0a && body.charCodeAt(end) !== 0x0d) {
        end += 1;
      }
      if (operands.length > 0) {
        pushIndented(operands.join(" "));
        operands = [];
      }
      pushIndented(body.slice(i, end));
      i = end;
      continue;
    }

    if (ch === 0x28) {
      const end = readBalancedParenString(body, i);
      operands.push(body.slice(i, end).replace(/[\r\n]+/g, " "));
      i = end;
      continue;
    }

    if (ch === 0x3c) {
      const end = readAngleToken(body, i);
      operands.push(body.slice(i, end).replace(/[\r\n]+/g, " "));
      i = end;
      continue;
    }

    if (ch === 0x5b) {
      const end = readBracketArray(body, i);
      operands.push(body.slice(i, end).replace(/[\r\n]+/g, " "));
      i = end;
      continue;
    }

    if (ch === 0x2f) {
      let end = i + 1;
      while (
        end < body.length &&
        !isWhitespaceChar(body.charCodeAt(end)) &&
        !isDelimiterChar(body.charCodeAt(end))
      ) {
        end += 1;
      }
      operands.push(body.slice(i, end));
      i = end;
      continue;
    }

    let end = i;
    while (
      end < body.length &&
      !isWhitespaceChar(body.charCodeAt(end)) &&
      !isDelimiterChar(body.charCodeAt(end))
    ) {
      end += 1;
    }
    if (end === i) {
      operands.push(body[i]!);
      i += 1;
      continue;
    }

    const token = body.slice(i, end);
    i = end;

    if (isPdfNumberOrBoolOrNull(token)) {
      operands.push(token);
      continue;
    }

    if (token === "BI") {
      if (operands.length > 0) {
        pushIndented(operands.join(" "));
        operands = [];
      }
      inInlineImageDict = true;
      pushIndented(annotated ? `BI % ${STREAM_OP_COMMENTS.BI}` : "BI");
      continue;
    }

    if (inInlineImageDict && token === "ID") {
      const prefix = operands.length > 0 ? `${operands.join(" ")} ` : "";
      operands = [];
      inInlineImageDict = false;
      const eiEnd = findInlineImageEnd(body, i);
      const rawPayload = body.slice(i, Math.max(i, eiEnd - 2)).trim();
      const summary = /^<\d+\s+bytes>$/.test(rawPayload)
        ? rawPayload
        : `<inline image ${Math.max(0, eiEnd - i - 2)} B>`;
      const base = `${prefix}ID ${summary} EI`;
      pushIndented(annotated ? `${base} % ${STREAM_OP_COMMENTS.EI}` : base);
      i = eiEnd;
      continue;
    }

    if (inInlineImageDict) {
      operands.push(token);
      continue;
    }

    if (CLOSE_BLOCK_OPS.has(token)) {
      indent = Math.max(0, indent - 1);
    }

    const comment = annotated ? STREAM_OP_COMMENTS[token] : undefined;
    const lineText = operands.length > 0 ? `${operands.join(" ")} ${token}` : token;
    operands = [];
    pushIndented(comment ? `${lineText} % ${comment}` : lineText);

    if (OPEN_BLOCK_OPS.has(token)) {
      indent += 1;
    }
  }

  if (operands.length > 0) {
    pushIndented(operands.join(" "));
  }
  return lines.join("\n");
}

function collectLineStreamOperators(line: string): { ops: string[]; hasComment: boolean } {
  const ops: string[] = [];
  const seen = new Set<string>();
  let i = 0;

  while (i < line.length) {
    const ch = line.charCodeAt(i);
    if (isWhitespaceChar(ch)) {
      i += 1;
      continue;
    }
    if (ch === 0x25) {
      return { ops, hasComment: true };
    }
    if (ch === 0x28) {
      i = readBalancedParenString(line, i);
      continue;
    }
    if (ch === 0x3c) {
      i = readAngleToken(line, i);
      continue;
    }
    if (ch === 0x5b) {
      i = readBracketArray(line, i);
      continue;
    }
    if (ch === 0x2f) {
      let end = i + 1;
      while (
        end < line.length &&
        !isWhitespaceChar(line.charCodeAt(end)) &&
        !isDelimiterChar(line.charCodeAt(end))
      ) {
        end += 1;
      }
      i = end;
      continue;
    }

    let end = i;
    while (
      end < line.length &&
      !isWhitespaceChar(line.charCodeAt(end)) &&
      !isDelimiterChar(line.charCodeAt(end))
    ) {
      end += 1;
    }
    if (end === i) {
      i += 1;
      continue;
    }
    const token = line.slice(i, end);
    i = end;
    if (!isPdfNumberOrBoolOrNull(token) && STREAM_OP_COMMENTS[token] && !seen.has(token)) {
      seen.add(token);
      ops.push(token);
    }
  }

  return { ops, hasComment: false };
}

function annotateContentStreamInline(body: string): string {
  const lines = body.split("\n");
  const out = lines.map((rawLine) => {
    const hasTrailingCr = rawLine.endsWith("\r");
    const line = hasTrailingCr ? rawLine.slice(0, -1) : rawLine;
    if (!line.trim()) return rawLine;

    const { ops, hasComment } = collectLineStreamOperators(line);
    if (hasComment || ops.length === 0) return rawLine;

    let comment: string;
    if (ops.length === 1) {
      comment = STREAM_OP_COMMENTS[ops[0]!] ?? "";
    } else {
      const summary = ops
        .slice(0, 4)
        .map((op) => `${op}:${STREAM_OP_COMMENTS[op]}`)
        .join("; ");
      comment = ops.length > 4 ? `${summary} 等` : summary;
    }
    return comment ? `${line} % ${comment}${hasTrailingCr ? "\r" : ""}` : rawLine;
  });
  return out.join("\n");
}

export function formatContentStreamBody(
  body: string,
  options: { formatted: boolean; annotated: boolean },
): string {
  if (!options.formatted && !options.annotated) return body;
  if (!body.trim()) return body;
  if (body.length > MAX_FORMAT_STREAM_CHARS) {
    return options.annotated
      ? `${body}\n% [提示] 当前内容流超过 ${(MAX_FORMAT_STREAM_CHARS / 1024).toFixed(0)} KiB，已跳过逐指令注释以保持响应流畅`
      : body;
  }

  if (options.formatted) {
    return formatContentStreamStructured(body, options.annotated);
  }
  return annotateContentStreamInline(body);
}

function hasUnescapedHexByteEscape(text: string): boolean {
  let backslashes = 0;
  for (let i = 0; i < text.length; i++) {
    const ch = text.charCodeAt(i);
    if (ch === 0x5c) {
      backslashes += 1;
      continue;
    }
    if (
      ch === 0x78 && // 'x'
      backslashes % 2 === 1 &&
      i + 2 < text.length &&
      /^[0-9A-Fa-f]{2}$/.test(text.slice(i + 1, i + 3))
    ) {
      return true;
    }
    backslashes = 0;
  }
  return false;
}

export function looksLikePlainContentStream(body: string): boolean {
  if (!body || !body.trim() || body.length > MAX_FORMAT_STREAM_CHARS) return false;
  if (hasUnescapedHexByteEscape(body)) return false;
  if (body.trimStart().startsWith("<")) return false;

  const sample = body.slice(0, 4096);
  const { ops } = collectLineStreamOperators(sample);
  return ops.length > 0;
}
