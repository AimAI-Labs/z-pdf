import type { PdfRevisionObject } from "../api";

export type ObjectKindCategory = "signature" | "form" | "stream" | "structure" | "neutral";

export interface PdfObjectKindMeta {
  kind: string;
  label: string;
  description: string;
  category: ObjectKindCategory;
  priority: number;
}

export interface GroupedRevisionObjects extends PdfObjectKindMeta {
  count: number;
  objRefs: string[];
}

const EXACT_KIND_META: Record<string, Omit<PdfObjectKindMeta, "kind">> = {
  Sig: {
    label: "数字签名字典",
    description: "包含签名 /ByteRange、PKCS#7 /Contents 载荷及签名时间等密码学元数据",
    category: "signature",
    priority: 10,
  },
  "Annot/Widget": {
    label: "表单/签章控件",
    description: "页面上承载签名框或表单输入域的 Widget 批注对象",
    category: "form",
    priority: 20,
  },
  "Annot/Stamp": {
    label: "图章批注",
    description: "页面上附加的图章或印章可视化批注对象",
    category: "signature",
    priority: 22,
  },
  "Stream/Form": {
    label: "外观/表单流",
    description: "签章外观（/AP）、印章矢量模板或 Form XObject 绘图子流",
    category: "stream",
    priority: 30,
  },
  "Stream/Image": {
    label: "图像流",
    description: "印章图片、扫描页底图或页面内嵌的位图资源流",
    category: "stream",
    priority: 35,
  },
  "Stream/Metadata": {
    label: "XMP 元数据流",
    description: "文档或对象的 XML/XMP 元数据流（作者、工具、时间戳等）",
    category: "structure",
    priority: 55,
  },
  "Stream/XRef": {
    label: "交叉引用流",
    description: "PDF 1.5+ 压缩交叉引用流，索引本层新增或覆盖的间接对象偏移",
    category: "structure",
    priority: 60,
  },
  "Stream/ObjStm": {
    label: "压缩对象流",
    description: "将多个小型非流对象打包压缩存储的 Object Stream",
    category: "structure",
    priority: 62,
  },
  Stream: {
    label: "页面内容/资源流",
    description: "页面绘制指令（文字、线条、图形）或其他通用数据流",
    category: "stream",
    priority: 40,
  },
  Catalog: {
    label: "文档根目录",
    description: "PDF Catalog 根对象，记录页面树、/AcroForm、/Perms 与 /DSS 入口",
    category: "structure",
    priority: 45,
  },
  Pages: {
    label: "页面树节点",
    description: "管理 PDF 页面集合与页数的页面树节点",
    category: "structure",
    priority: 48,
  },
  Page: {
    label: "页面字典",
    description: "单页结构描述（尺寸 MediaBox、内容流引用、批注列表 /Annots）",
    category: "structure",
    priority: 46,
  },
  Font: {
    label: "字体对象",
    description: "页面或表单文本使用的字体定义（Type0 / TrueType / Type1 等）",
    category: "neutral",
    priority: 70,
  },
  FontDescriptor: {
    label: "字体描述符",
    description: "字体度量、字形边界与嵌入字体流引用",
    category: "neutral",
    priority: 72,
  },
  ExtGState: {
    label: "扩展图形状态",
    description: "透明度、混合模式、线宽等图形渲染状态参数字典",
    category: "neutral",
    priority: 75,
  },
  Encoding: {
    label: "字符编码表",
    description: "字体字符码与字形名称的映射规则",
    category: "neutral",
    priority: 78,
  },
  OCG: {
    label: "可选内容图层",
    description: "控制图层可见性的 OCG（Optional Content Group）字典",
    category: "structure",
    priority: 50,
  },
  XRef: {
    label: "交叉引用表",
    description: "记录间接对象文件字节偏移的交叉引用索引",
    category: "structure",
    priority: 61,
  },
  Dictionary: {
    label: "通用字典对象",
    description: "辅助配置字典（如 /DR 默认资源、/AP 外观映射或转换参数）",
    category: "neutral",
    priority: 85,
  },
  Array: {
    label: "数组对象",
    description: "PDF 数组对象（如字段集合、坐标或引用列表）",
    category: "neutral",
    priority: 88,
  },
  Object: {
    label: "通用间接对象",
    description: "未被归类为特定字典/流的间接对象",
    category: "neutral",
    priority: 95,
  },
};

export function describeRevisionObjectKind(kind: string): PdfObjectKindMeta {
  const exact = EXACT_KIND_META[kind];
  if (exact) {
    return { kind, ...exact };
  }
  if (kind.startsWith("Annot/")) {
    const sub = kind.slice("Annot/".length);
    return {
      kind,
      label: `页面批注 (${sub})`,
      description: `类型为 /${sub} 的页面批注对象`,
      category: "form",
      priority: 25,
    };
  }
  if (kind.startsWith("Stream/")) {
    const sub = kind.slice("Stream/".length);
    return {
      kind,
      label: `${sub} 数据流`,
      description: `子类型为 /${sub} 的 PDF 压缩或二进制数据流`,
      category: "stream",
      priority: 42,
    };
  }
  if (kind.startsWith("Font/")) {
    const sub = kind.slice("Font/".length);
    return {
      kind,
      label: `字体 (${sub})`,
      description: `子类型为 /${sub} 的字体定义字典`,
      category: "neutral",
      priority: 71,
    };
  }
  return {
    kind,
    label: kind,
    description: `PDF /${kind} 类型对象`,
    category: "neutral",
    priority: 90,
  };
}

export function groupRevisionObjects(
  objects: readonly PdfRevisionObject[],
): GroupedRevisionObjects[] {
  const buckets = new Map<string, GroupedRevisionObjects>();
  for (const obj of objects) {
    const existing = buckets.get(obj.kind);
    if (existing) {
      existing.count += 1;
      existing.objRefs.push(obj.objRef);
      continue;
    }
    const meta = describeRevisionObjectKind(obj.kind);
    buckets.set(obj.kind, {
      ...meta,
      count: 1,
      objRefs: [obj.objRef],
    });
  }
  return [...buckets.values()].sort(
    (a, b) => a.priority - b.priority || b.count - a.count || a.kind.localeCompare(b.kind),
  );
}
