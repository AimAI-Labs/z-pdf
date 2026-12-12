export type StructureMode = "single" | "incremental";

export type PhysicalSegmentKind =
  | "header"
  | "object"
  | "stream-object"
  | "xref"
  | "trailer"
  | "eof";

export interface PdfPhysicalSegment {
  id: string;
  label: string;
  shortLabel: string;
  kind: PhysicalSegmentKind;
  revision: 1 | 2;
  objectNumber?: number;
  byteOffset: number;
  byteLength: number;
  lineStart: number;
  lineEnd: number;
  summary: string;
  dictKeys: string[];
  overriddenBy?: string;
}

export interface PdfLineRef {
  token: string;
  targetSegmentId: string;
}

export interface PdfSourceLine {
  lineNumber: number;
  byteOffset: number;
  text: string;
  segmentId: string;
  refs: PdfLineRef[];
}

export interface CosGraphNode {
  id: string;
  segmentId: string;
  label: string;
  sublabel: string;
  revision: 1 | 2;
  x: number;
  y: number;
  role: "entry" | "root" | "page" | "stream" | "font" | "annot" | "sig" | "superseded";
}

export interface CosGraphEdge {
  from: string;
  to: string;
  label: string;
  dashed?: boolean;
}

export interface ParseTraceStep {
  id: string;
  title: string;
  description: string;
  segmentId: string;
}

export interface PdfStructureDocument {
  mode: StructureMode;
  totalBytes: number;
  segments: PdfPhysicalSegment[];
  lines: PdfSourceLine[];
  nodes: CosGraphNode[];
  edges: CosGraphEdge[];
  traceSteps: ParseTraceStep[];
}

interface RawChunk {
  id: string;
  label: string;
  shortLabel: string;
  kind: PhysicalSegmentKind;
  revision: 1 | 2;
  objectNumber?: number;
  text: string;
  summary: string;
  dictKeys: string[];
  overriddenBy?: string;
}

const textEncoder = new TextEncoder();

function utf8Bytes(text: string): number {
  return textEncoder.encode(text).byteLength;
}

function padOffset(offset: number): string {
  return String(offset).padStart(10, "0");
}

function buildRevision1Chunks(): {
  chunks: RawChunk[];
  offsets: Record<number, number>;
  xref1Offset: number;
} {
  const chunks: RawChunk[] = [];
  const offsets: Record<number, number> = {};
  let cursor = 0;

  const pushChunk = (chunk: RawChunk) => {
    const start = cursor;
    cursor += utf8Bytes(chunk.text);
    if (chunk.objectNumber !== undefined) {
      offsets[chunk.objectNumber] = start;
    }
    chunks.push(chunk);
    return start;
  };

  pushChunk({
    id: "header",
    label: "Header 文件头",
    shortLabel: "Header",
    kind: "header",
    revision: 1,
    text: "%PDF-1.7\n%\xE2\xE3\xCF\xD3\n",
    summary: "声明 PDF 规范版本与高位非 ASCII 注释，提示传输工具以二进制方式对待文件。",
    dictKeys: [],
  });

  pushChunk({
    id: "obj-1",
    label: "1 0 obj (Catalog 根字典)",
    shortLabel: "1 0 Catalog",
    kind: "object",
    revision: 1,
    objectNumber: 1,
    text: "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n",
    summary: "文档逻辑树入口，通过 /Pages 指向页面树根节点 2 0 R。",
    dictKeys: ["/Type", "/Pages"],
  });

  pushChunk({
    id: "obj-2",
    label: "2 0 obj (Pages 页面树)",
    shortLabel: "2 0 Pages",
    kind: "object",
    revision: 1,
    objectNumber: 2,
    text: "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n",
    summary: "页面树节点，汇总总页数 /Count 并列出所有子页面对象 /Kids。",
    dictKeys: ["/Type", "/Kids", "/Count"],
  });

  pushChunk({
    id: "obj-3-r1",
    label: "3 0 obj (Page 页面 · Rev 1)",
    shortLabel: "3 0 Page",
    kind: "object",
    revision: 1,
    objectNumber: 3,
    text: "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 360 260] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>\nendobj\n",
    summary: "定义页面物理尺寸 /MediaBox、所需字体资源 /Resources 及页面绘制流 /Contents。",
    dictKeys: ["/Type", "/Parent", "/MediaBox", "/Resources", "/Font", "/Contents"],
  });

  const streamBody = "BT /F1 18 Tf 40 160 Td (Hello PDF Stream!) Tj ET";
  const streamLen = utf8Bytes(streamBody);
  pushChunk({
    id: "obj-4",
    label: "4 0 obj (Page Content Stream)",
    shortLabel: "4 0 Stream",
    kind: "stream-object",
    revision: 1,
    objectNumber: 4,
    text: `4 0 obj\n<< /Length ${streamLen} >>\nstream\n${streamBody}\nendstream\nendobj\n`,
    summary: "页面内容流对象：字典 /Length 声明后紧跟 stream ... endstream 绘图指令字节。",
    dictKeys: ["/Length"],
  });

  pushChunk({
    id: "obj-5",
    label: "5 0 obj (Font 字体资源)",
    shortLabel: "5 0 Font",
    kind: "object",
    revision: 1,
    objectNumber: 5,
    text: "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n",
    summary: "页面 /Resources /Font 映射的 /F1 字体定义（标准内置 Type1 Helvetica）。",
    dictKeys: ["/Type", "/Subtype", "/BaseFont"],
  });

  const xrefLines = [
    "xref",
    "0 6",
    "0000000000 65535 f ",
    `${padOffset(offsets[1]!)} 00000 n `,
    `${padOffset(offsets[2]!)} 00000 n `,
    `${padOffset(offsets[3]!)} 00000 n `,
    `${padOffset(offsets[4]!)} 00000 n `,
    `${padOffset(offsets[5]!)} 00000 n `,
  ].join("\n");

  const xref1Offset = pushChunk({
    id: "xref-1",
    label: "xref (Rev 1 交叉引用表)",
    shortLabel: "xref #1",
    kind: "xref",
    revision: 1,
    text: `${xrefLines}\n`,
    summary: "记录对象 0..5 的精确字节偏移量，解析器无需全盘扫描即可 O(1) 随机读取对象。",
    dictKeys: [],
  });

  pushChunk({
    id: "trailer-1",
    label: "trailer (Rev 1 文件尾字典)",
    shortLabel: "trailer #1",
    kind: "trailer",
    revision: 1,
    text: "trailer\n<< /Size 6 /Root 1 0 R >>\n",
    summary: "指向文档根对象 /Root 1 0 R，是解析器从文件尾向上定位对象树的桥梁。",
    dictKeys: ["/Size", "/Root"],
  });

  pushChunk({
    id: "eof-1",
    label: "startxref & %%EOF (Rev 1)",
    shortLabel: "EOF #1",
    kind: "eof",
    revision: 1,
    text: `startxref\n${xref1Offset}\n%%EOF\n`,
    summary: `文件尾标记，startxref 指向本次 xref 的起始字节偏移 (${xref1Offset})。`,
    dictKeys: [],
  });

  return { chunks, offsets, xref1Offset };
}

export function buildPdfStructureDocument(mode: StructureMode): PdfStructureDocument {
  const rev1 = buildRevision1Chunks();
  const rawChunks = [...rev1.chunks];

  if (mode === "incremental") {
    let cursor = rawChunks.reduce((acc, item) => acc + utf8Bytes(item.text), 0);
    const rev2Offsets: Record<number, number> = {};

    // 标记 Rev 1 中的 3 0 obj 与 eof-1 在增量模式下的说明
    const oldPage = rawChunks.find((c) => c.id === "obj-3-r1");
    if (oldPage) {
      oldPage.overriddenBy = "obj-3-r2";
      oldPage.summary =
        "Rev 1 原版 Page 字典（在文件内部保留原样不被抹除，但在 Rev 2 中被新版 3 0 obj 逻辑覆盖）。";
    }

    const pushRev2 = (chunk: RawChunk) => {
      const start = cursor;
      cursor += utf8Bytes(chunk.text);
      if (chunk.objectNumber !== undefined) {
        rev2Offsets[chunk.objectNumber] = start;
      }
      rawChunks.push(chunk);
      return start;
    };

    pushRev2({
      id: "obj-3-r2",
      label: "3 0 obj (Page 覆盖更新 · Rev 2)",
      shortLabel: "3 0 Page*",
      kind: "object",
      revision: 2,
      objectNumber: 3,
      text: "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 360 260] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R /Annots [6 0 R] >>\nendobj\n",
      summary: "增量追加同号对象 3 0 obj，新增 /Annots [6 0 R] 挂载签章控件，保持前面字节零改动！",
      dictKeys: ["/Type", "/Parent", "/MediaBox", "/Resources", "/Contents", "/Annots"],
    });

    pushRev2({
      id: "obj-6",
      label: "6 0 obj (Signature Widget 签章域)",
      shortLabel: "6 0 Widget",
      kind: "object",
      revision: 2,
      objectNumber: 6,
      text: "6 0 obj\n<< /Type /Annot /Subtype /Widget /FT /Sig /T (Signature1) /Rect [220 30 330 90] /P 3 0 R /AP << /N 7 0 R >> /V 8 0 R >>\nendobj\n",
      summary: "签名表单控件：/AP /N 指向印章外观流 7 0 R，/V 指向签名字典 8 0 R。",
      dictKeys: ["/Type", "/Subtype", "/FT", "/T", "/Rect", "/P", "/AP", "/N", "/V"],
    });

    const apBody = "q 0.8 0.1 0.1 RG 2 w 2 2 106 56 re S BT /F1 12 Tf 18 24 Td (SIGNED) Tj ET Q";
    pushRev2({
      id: "obj-7",
      label: "7 0 obj (签章外观 Form XObject)",
      shortLabel: "7 0 AP Stream",
      kind: "stream-object",
      revision: 2,
      objectNumber: 7,
      text: `7 0 obj\n<< /Type /XObject /Subtype /Form /BBox [0 0 110 60] /Resources << /Font << /F1 5 0 R >> >> /Length ${utf8Bytes(apBody)} >>\nstream\n${apBody}\nendstream\nendobj\n`,
      summary: "印章可视外观流（Form XObject），独立于页面正文流，支持自包含图形指令。",
      dictKeys: ["/Type", "/Subtype", "/BBox", "/Resources", "/Length"],
    });

    pushRev2({
      id: "obj-8",
      label: "8 0 obj (Sig 签名字典)",
      shortLabel: "8 0 Sig /V",
      kind: "object",
      revision: 2,
      objectNumber: 8,
      text: "8 0 obj\n<< /Type /Sig /Filter /Adobe.PPKLite /SubFilter /adbe.pkcs7.detached /ByteRange [0 692 732 418] /Contents <308200...0000> >>\nendobj\n",
      summary:
        "数字签名载荷字典：/ByteRange 挖空跳过 /Contents 十六进制 CMS 块，并对前后字节求摘要。",
      dictKeys: ["/Type", "/Filter", "/SubFilter", "/ByteRange", "/Contents"],
    });

    const xref2Lines = [
      "xref",
      "3 1",
      `${padOffset(rev2Offsets[3]!)} 00000 n `,
      "6 3",
      `${padOffset(rev2Offsets[6]!)} 00000 n `,
      `${padOffset(rev2Offsets[7]!)} 00000 n `,
      `${padOffset(rev2Offsets[8]!)} 00000 n `,
    ].join("\n");

    const xref2Offset = pushRev2({
      id: "xref-2",
      label: "xref (Rev 2 增量分段引用表)",
      shortLabel: "xref #2",
      kind: "xref",
      revision: 2,
      text: `${xref2Lines}\n`,
      summary: "仅记录 Rev 2 变动与新增对象（3 号、6~8 号），其余对象回溯 Rev 1 xref。",
      dictKeys: [],
    });

    pushRev2({
      id: "trailer-2",
      label: "trailer (Rev 2 含 /Prev 指针)",
      shortLabel: "trailer #2",
      kind: "trailer",
      revision: 2,
      text: `trailer\n<< /Size 9 /Root 1 0 R /Prev ${rev1.xref1Offset} >>\n`,
      summary: `通过 /Prev ${rev1.xref1Offset} 串联起上一版交叉引用表，形成不可篡改的增量修订链。`,
      dictKeys: ["/Size", "/Root", "/Prev"],
    });

    pushRev2({
      id: "eof-2",
      label: "startxref & %%EOF (Rev 2)",
      shortLabel: "EOF #2",
      kind: "eof",
      revision: 2,
      text: `startxref\n${xref2Offset}\n%%EOF\n`,
      summary: `最终文件尾，解析器永远从最后一个 %%EOF 与 startxref (${xref2Offset}) 倒序启程。`,
      dictKeys: [],
    });
  }

  // 生成物理切片列表与带真实字节偏移、引用跳转信息的源码行
  const segments: PdfPhysicalSegment[] = [];
  const lines: PdfSourceLine[] = [];
  const objectSegmentByNumber = new Map<number, string>();
  for (const chunk of rawChunks) {
    if (chunk.objectNumber !== undefined) {
      // 后出现的同号对象会覆盖 Map，符合增量更新规则
      objectSegmentByNumber.set(chunk.objectNumber, chunk.id);
    }
  }

  let runningOffset = 0;
  let lineNum = 1;

  for (const chunk of rawChunks) {
    const segStartOffset = runningOffset;
    const segLength = utf8Bytes(chunk.text);
    const trimmedLines = chunk.text.replace(/\n$/, "").split("\n");
    const lineStart = lineNum;

    for (const lineText of trimmedLines) {
      const refs: PdfLineRef[] = [];
      const refRegex = /\b(\d+)\s+0\s+R\b/g;
      let match: RegExpExecArray | null = refRegex.exec(lineText);
      while (match) {
        const objNum = Number(match[1]);
        const targetSegmentId = objectSegmentByNumber.get(objNum);
        if (targetSegmentId) {
          refs.push({ token: match[0], targetSegmentId });
        }
        match = refRegex.exec(lineText);
      }

      lines.push({
        lineNumber: lineNum,
        byteOffset: runningOffset,
        text: lineText,
        segmentId: chunk.id,
        refs,
      });
      runningOffset += utf8Bytes(`${lineText}\n`);
      lineNum += 1;
    }

    segments.push({
      id: chunk.id,
      label: chunk.label,
      shortLabel: chunk.shortLabel,
      kind: chunk.kind,
      revision: chunk.revision,
      objectNumber: chunk.objectNumber,
      byteOffset: segStartOffset,
      byteLength: segLength,
      lineStart,
      lineEnd: lineNum - 1,
      summary: chunk.summary,
      dictKeys: chunk.dictKeys,
      overriddenBy: chunk.overriddenBy,
    });
  }

  // 构建 COS 关系图与倒序解析步进链路
  const nodes: CosGraphNode[] =
    mode === "single"
      ? [
          {
            id: "n-trailer",
            segmentId: "trailer-1",
            label: "trailer",
            sublabel: "/Root 1 0 R",
            revision: 1,
            x: 56,
            y: 24,
            role: "entry",
          },
          {
            id: "n-1",
            segmentId: "obj-1",
            label: "1 0 obj",
            sublabel: "/Catalog",
            revision: 1,
            x: 56,
            y: 108,
            role: "root",
          },
          {
            id: "n-2",
            segmentId: "obj-2",
            label: "2 0 obj",
            sublabel: "/Pages",
            revision: 1,
            x: 56,
            y: 192,
            role: "page",
          },
          {
            id: "n-3",
            segmentId: "obj-3-r1",
            label: "3 0 obj",
            sublabel: "/Page",
            revision: 1,
            x: 230,
            y: 192,
            role: "page",
          },
          {
            id: "n-4",
            segmentId: "obj-4",
            label: "4 0 obj",
            sublabel: "Content Stream",
            revision: 1,
            x: 404,
            y: 142,
            role: "stream",
          },
          {
            id: "n-5",
            segmentId: "obj-5",
            label: "5 0 obj",
            sublabel: "/Font /F1",
            revision: 1,
            x: 404,
            y: 238,
            role: "font",
          },
        ]
      : [
          {
            id: "n-trailer2",
            segmentId: "trailer-2",
            label: "trailer #2",
            sublabel: "/Root & /Prev",
            revision: 2,
            x: 52,
            y: 24,
            role: "entry",
          },
          {
            id: "n-1",
            segmentId: "obj-1",
            label: "1 0 obj",
            sublabel: "/Catalog",
            revision: 1,
            x: 52,
            y: 108,
            role: "root",
          },
          {
            id: "n-2",
            segmentId: "obj-2",
            label: "2 0 obj",
            sublabel: "/Pages",
            revision: 1,
            x: 52,
            y: 192,
            role: "page",
          },
          {
            id: "n-3-old",
            segmentId: "obj-3-r1",
            label: "3 0 (旧)",
            sublabel: "已被 Rev 2 覆盖",
            revision: 1,
            x: 222,
            y: 266,
            role: "superseded",
          },
          {
            id: "n-3",
            segmentId: "obj-3-r2",
            label: "3 0 obj*",
            sublabel: "/Page (Rev 2)",
            revision: 2,
            x: 222,
            y: 162,
            role: "page",
          },
          {
            id: "n-4",
            segmentId: "obj-4",
            label: "4 0 obj",
            sublabel: "Content Stream",
            revision: 1,
            x: 402,
            y: 74,
            role: "stream",
          },
          {
            id: "n-5",
            segmentId: "obj-5",
            label: "5 0 obj",
            sublabel: "/Font /F1",
            revision: 1,
            x: 402,
            y: 146,
            role: "font",
          },
          {
            id: "n-6",
            segmentId: "obj-6",
            label: "6 0 obj",
            sublabel: "/Widget /Sig",
            revision: 2,
            x: 222,
            y: 54,
            role: "annot",
          },
          {
            id: "n-7",
            segmentId: "obj-7",
            label: "7 0 obj",
            sublabel: "印章 /AP Stream",
            revision: 2,
            x: 402,
            y: 220,
            role: "stream",
          },
          {
            id: "n-8",
            segmentId: "obj-8",
            label: "8 0 obj",
            sublabel: "签名字典 /V",
            revision: 2,
            x: 402,
            y: 288,
            role: "sig",
          },
        ];

  const edges: CosGraphEdge[] =
    mode === "single"
      ? [
          { from: "n-trailer", to: "n-1", label: "/Root" },
          { from: "n-1", to: "n-2", label: "/Pages" },
          { from: "n-2", to: "n-3", label: "/Kids" },
          { from: "n-3", to: "n-4", label: "/Contents" },
          { from: "n-3", to: "n-5", label: "/Font /F1" },
        ]
      : [
          { from: "n-trailer2", to: "n-1", label: "/Root" },
          { from: "n-1", to: "n-2", label: "/Pages" },
          { from: "n-2", to: "n-3", label: "/Kids (取新版 3 0)" },
          { from: "n-3", to: "n-3-old", label: "增量覆盖", dashed: true },
          { from: "n-3", to: "n-4", label: "/Contents" },
          { from: "n-3", to: "n-5", label: "/Font" },
          { from: "n-3", to: "n-6", label: "/Annots" },
          { from: "n-6", to: "n-7", label: "/AP /N" },
          { from: "n-6", to: "n-8", label: "/V" },
        ];

  const traceSteps: ParseTraceStep[] =
    mode === "single"
      ? [
          {
            id: "t-eof",
            title: "1. 从末尾读取 %%EOF 与 startxref",
            description:
              "PDF 解析器永远先从文件尾部向前搜索 %%EOF，读取紧邻上方的 startxref 字节偏移。",
            segmentId: "eof-1",
          },
          {
            id: "t-xref",
            title: "2. 跳转并装载 xref 交叉引用表",
            description:
              "按 startxref 给出的精确偏移直达 xref，建出对象号 1..5 → 字节偏移的索引映射。",
            segmentId: "xref-1",
          },
          {
            id: "t-trailer",
            title: "3. 读取 trailer 获取 /Root",
            description: "紧跟 xref 的 trailer 指出文档根对象为 1 0 R。",
            segmentId: "trailer-1",
          },
          {
            id: "t-catalog",
            title: "4. 解析 1 0 Catalog → 2 0 Pages",
            description: "顺着 /Pages 找到页面树根节点 2 0 R。",
            segmentId: "obj-1",
          },
          {
            id: "t-page",
            title: "5. 定位第 1 页对象 3 0 obj",
            description: "从 /Kids [3 0 R] 取得页面画布尺寸与资源字典。",
            segmentId: "obj-3-r1",
          },
          {
            id: "t-stream",
            title: "6. 解码 4 0 obj 内容流渲染画面",
            description: "最终根据 /Contents 4 0 R 跳转读取并执行绘制流。",
            segmentId: "obj-4",
          },
        ]
      : [
          {
            id: "t-eof2",
            title: "1. 锁定最后一个 %%EOF 与 startxref",
            description: "存在增量修改时，解析器总是忽略前文旧 EOF，先读取文件最末端的 startxref。",
            segmentId: "eof-2",
          },
          {
            id: "t-xref2",
            title: "2. 装载 Rev 2 增量 xref（含 3, 6~8）",
            description: "Rev 2 表优先注册了新版 3 0 obj 及新增的 6~8 号签章相关对象。",
            segmentId: "xref-2",
          },
          {
            id: "t-prev",
            title: "3. 顺着 trailer /Prev 回溯 Rev 1 xref",
            description:
              "trailer #2 的 /Prev 指向第一版 xref，补齐未修改的对象 1、2、4、5，旧版 3 0 被新表遮蔽。",
            segmentId: "xref-1",
          },
          {
            id: "t-page2",
            title: "4. 命中新版 3 0 obj 发现 /Annots [6 0 R]",
            description: "解析器读取到覆盖后的页面对象，发现挂在页面上的签章域 6 0 R。",
            segmentId: "obj-3-r2",
          },
          {
            id: "t-ap",
            title: "5. 渲染 7 0 obj 印章外观流",
            description: "控件 /AP /N 指向 7 0 obj Form XObject，在页面指定 /Rect 区域绘制红章。",
            segmentId: "obj-7",
          },
          {
            id: "t-sig",
            title: "6. 提取 8 0 obj /ByteRange 验签",
            description: "读取签名字典中的 /ByteRange，跳过 /Contents 占位区并对两侧字节重算哈希。",
            segmentId: "obj-8",
          },
        ];

  return {
    mode,
    totalBytes: runningOffset,
    segments,
    lines,
    nodes,
    edges,
    traceSteps,
  };
}
