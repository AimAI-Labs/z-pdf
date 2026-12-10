const MAX_ANNOTATED_STREAM_CHARS = 1_500_000;

const SECTION_COMMENT_HINTS: Array<[RegExp, string]> = [
  [/^% \[Trailer 字典\]$/, "% [Trailer 字典] — 文档尾部入口字典（定位根对象与元数据）"],
  [/^% \[Catalog 字典\](.*)$/, "% [Catalog 字典]$1 — PDF 文档根对象"],
  [/^% \[Info 元数据字典\](.*)$/, "% [Info 元数据字典]$1 — 文档作者、生成软件与时间元数据"],
  [/^% \[Catalog \/Perms 字典\](.*)$/, "% [Catalog /Perms 字典]$1 — 文档权限与使用权/认证签名入口"],
  [/^% \[AcroForm 字典\](.*)$/, "% [AcroForm 字典]$1 — 交互式表单与数字签名域根节点"],
  [/^% \[Page 字典\]$/, "% [Page 字典] — 当前页结构定义（页面尺寸、资源、内容与批注）"],
  [/^% \[Page \/Resources\](.*)$/, "% [Page /Resources]$1 — 当前页引用的字体、图像与 XObject 资源"],
  [/^% \[Page \/Contents #(\d+)\](.*)$/, "% [Page /Contents #$1]$2 — 当前页第 $1 段页面绘制内容流"],
  [/^% \[Form XObject\](.*)$/, "% [Form XObject]$1 — 可复用矢量表单 / 印章模板流"],
  [/^% \[签名字典 \/V\](.*)$/, "% [签名字典 /V]$1 — 数字签名 /ByteRange 与 CMS 载荷字典"],
  [/^% \[Appearance Stream\](.*)$/, "% [Appearance Stream]$1 — 控件或签章的外观绘制流"],
];

const DICT_KEY_COMMENTS: Record<string, string> = {
  "/Type": "对象类型标识",
  "/Subtype": "对象子类型",
  "/Root": "指向 Catalog 文档根对象",
  "/Info": "指向文档元数据字典",
  "/Size": "交叉引用表中的对象总数",
  "/Prev": "上一修订版本交叉引用偏移",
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
  "/ProcSet": "兼容旧规范的过程集声明",
  "/Contents": "页面内容流或签名 CMS 二进制载荷",
  "/Length": "数据流字节长度",
  "/Filter": "流解码过滤器或签名处理器名称",
  "/DecodeParms": "流过滤器解码参数",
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
};

const STREAM_OP_COMMENTS: Record<string, string> = {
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

function isZpdfMetaCommentLine(trimmed: string): boolean {
  if (!trimmed.startsWith("%")) return false;
  if (/^%PDF-\d+\.\d+/.test(trimmed)) return false;
  if (trimmed.startsWith("% ==") || trimmed.startsWith("% --")) return true;
  if (trimmed.startsWith("% ZPDF ")) return true;
  if (
    trimmed.startsWith("% 文件头:") ||
    trimmed.startsWith("% PDF 有效版本:") ||
    trimmed.startsWith("% 文件大小:") ||
    trimmed.startsWith("% 总页数:") ||
    trimmed.startsWith("% 第 ") ||
    trimmed.startsWith("% MediaBox=") ||
    trimmed.startsWith("% [")
  ) {
    return true;
  }
  return false;
}

function stripToPureParsedStream(rawText: string, contentStreamOnly: boolean): string {
  if (contentStreamOnly) return rawText;
  const lines = rawText.split(/\r?\n/);
  const out: string[] = [];
  let inStream = false;
  let pendingBlank = false;

  for (const line of lines) {
    const trimmed = line.trim();
    if (!inStream) {
      if (trimmed === "stream") {
        inStream = true;
        if (pendingBlank && out.length > 0) {
          out.push("");
          pendingBlank = false;
        }
        out.push(line);
        continue;
      }
      if (isZpdfMetaCommentLine(trimmed)) {
        continue;
      }
      if (trimmed.length === 0) {
        if (out.length > 0) pendingBlank = true;
        continue;
      }
      if (pendingBlank && out.length > 0) {
        out.push("");
        pendingBlank = false;
      }
      const cleaned = line.replace(/\s+%\s*\(effective=[^)]+\)\s*$/, "");
      out.push(cleaned);
    } else {
      out.push(line);
      if (trimmed === "endstream") {
        inStream = false;
      }
    }
  }
  return out.join("\n").trimEnd();
}

function annotateSectionComment(trimmed: string): string | null {
  for (const [pattern, replacement] of SECTION_COMMENT_HINTS) {
    if (pattern.test(trimmed)) {
      return trimmed.replace(pattern, replacement);
    }
  }
  const annotMatch = trimmed.match(/^% \[Annotation #(\d+) \/([^\]]+)\](.*)$/);
  if (annotMatch) {
    const [, idx, subtype, rest] = annotMatch;
    return `% [Annotation #${idx} /${subtype}]${rest} — 第 ${idx} 个页面批注/控件（类型 /${subtype}）`;
  }
  return null;
}

function annotateDictionaryLine(line: string): string {
  if (line.includes(" % ")) return line;
  const match = line.match(/^(\s+)(\/[A-Za-z0-9_.+-]+)\b/);
  if (!match) return line;
  const key = match[2];
  if (!key) return line;
  const hint = DICT_KEY_COMMENTS[key];
  if (!hint) return line;
  return `${line} % ${hint}`;
}

function isDelimiterChar(code: number): boolean {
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

function isWhitespaceChar(code: number): boolean {
  return (
    code === 0x20 ||
    code === 0x09 ||
    code === 0x0a ||
    code === 0x0d ||
    code === 0x0c ||
    code === 0x00
  );
}

function readBalancedParenString(src: string, start: number): number {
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

function readAngleToken(src: string, start: number): number {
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

function readBracketArray(src: string, start: number): number {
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

export function annotateContentStreamBody(body: string): string {
  if (!body.trim()) return body;
  if (body.length > MAX_ANNOTATED_STREAM_CHARS) {
    return `${body}\n% [提示] 当前内容流超过 ${(MAX_ANNOTATED_STREAM_CHARS / 1024).toFixed(0)} KiB，已跳过逐指令注释以保持响应流畅`;
  }

  const lines: string[] = [];
  let operands: string[] = [];
  let i = 0;
  let inInlineImageDict = false;

  while (i < body.length) {
    const ch = body.charCodeAt(i);
    if (isWhitespaceChar(ch)) {
      i += 1;
      continue;
    }

    if (ch === 0x25) {
      // % 原生注释
      let end = i + 1;
      while (end < body.length && body.charCodeAt(end) !== 0x0a && body.charCodeAt(end) !== 0x0d) {
        end += 1;
      }
      if (operands.length > 0) {
        lines.push(operands.join(" "));
        operands = [];
      }
      lines.push(body.slice(i, end));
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
        lines.push(operands.join(" "));
        operands = [];
      }
      inInlineImageDict = true;
      lines.push(`BI % ${STREAM_OP_COMMENTS.BI}`);
      continue;
    }

    if (inInlineImageDict && token === "ID") {
      const prefix = operands.length > 0 ? `${operands.join(" ")} ` : "";
      operands = [];
      inInlineImageDict = false;
      const eiEnd = findInlineImageEnd(body, i);
      const imageLen = Math.max(0, eiEnd - i - 2);
      lines.push(`${prefix}ID <inline image ${imageLen} B> EI % ${STREAM_OP_COMMENTS.EI}`);
      i = eiEnd;
      continue;
    }

    if (inInlineImageDict) {
      operands.push(token);
      continue;
    }

    const comment = STREAM_OP_COMMENTS[token];
    const lineText = operands.length > 0 ? `${operands.join(" ")} ${token}` : token;
    operands = [];
    lines.push(comment ? `${lineText} % ${comment}` : lineText);
  }

  if (operands.length > 0) {
    lines.push(operands.join(" "));
  }
  return lines.join("\n");
}

function formatAnnotatedRawStream(rawText: string, contentStreamOnly: boolean): string {
  if (contentStreamOnly) {
    return annotateContentStreamBody(rawText);
  }

  const lines = rawText.split(/\r?\n/);
  const out: string[] = [];
  let inStream = false;
  let streamLines: string[] = [];
  let remainingAnnotBudget = MAX_ANNOTATED_STREAM_CHARS;

  for (const line of lines) {
    const trimmed = line.trim();
    if (!inStream) {
      if (trimmed === "stream") {
        inStream = true;
        streamLines = [];
        out.push(line);
        continue;
      }
      const sectionHint = annotateSectionComment(trimmed);
      if (sectionHint !== null) {
        out.push(sectionHint);
        continue;
      }
      out.push(annotateDictionaryLine(line));
    } else if (trimmed === "endstream") {
      inStream = false;
      const rawBody = streamLines.join("\n");
      if (rawBody.startsWith("<stream ") && rawBody.endsWith(">")) {
        out.push(rawBody);
      } else if (remainingAnnotBudget > 0 && rawBody.length <= remainingAnnotBudget) {
        const annotatedBody = annotateContentStreamBody(rawBody);
        remainingAnnotBudget -= annotatedBody.length;
        if (annotatedBody.length > 0) {
          out.push(annotatedBody);
        }
      } else {
        if (rawBody.length > 0) {
          out.push(rawBody);
        }
        out.push("% [提示] 累计流体积超出注释上限，后续内容流保持原始输出");
      }
      out.push(line);
    } else {
      streamLines.push(line);
    }
  }

  if (inStream && streamLines.length > 0) {
    out.push(...streamLines);
  }
  return out.join("\n");
}

export function formatRawStreamDisplay(
  rawText: string,
  options: { annotated: boolean; contentStreamOnly?: boolean },
): string {
  if (!rawText) return "";
  const contentStreamOnly = options.contentStreamOnly === true;
  return options.annotated
    ? formatAnnotatedRawStream(rawText, contentStreamOnly)
    : stripToPureParsedStream(rawText, contentStreamOnly);
}
