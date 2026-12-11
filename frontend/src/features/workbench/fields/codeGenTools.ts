import type {
  Field,
  FieldValue,
  PdfXfaResult,
  SignaturePlacement,
  XfaTemplateField,
} from "../types";

export interface CodeSnippetItem {
  id: string;
  label: string;
  hint: string;
  language: "json" | "typescript" | "java" | "bash";
  generate: () => string;
}

function toSafeIdentifier(raw: string, fallbackPrefix: string, index: number): string {
  const tokens = raw
    .replace(/[^a-zA-Z0-9_]+/g, " ")
    .trim()
    .split(/\s+/)
    .filter(Boolean);
  if (tokens.length === 0) return `${fallbackPrefix}${index + 1}`;
  const camel = tokens
    .map((part, idx) => {
      const lower = part.toLowerCase();
      return idx === 0 ? lower : lower.charAt(0).toUpperCase() + lower.slice(1);
    })
    .join("");
  return /^[a-zA-Z_]/.test(camel) ? camel : `${fallbackPrefix}_${camel}`;
}

function makeUniqueIdentifiers(names: readonly string[], prefix = "field"): Map<string, string> {
  const used = new Set<string>();
  const map = new Map<string, string>();
  names.forEach((raw, index) => {
    let base = toSafeIdentifier(raw, prefix, index);
    let candidate = base;
    let seq = 2;
    while (used.has(candidate)) {
      candidate = `${base}${seq++}`;
    }
    used.add(candidate);
    map.set(raw, candidate);
  });
  return map;
}

function escapeJavaString(text: string): string {
  return text
    .replace(/\\/g, "\\\\")
    .replace(/"/g, '\\"')
    .replace(/\r/g, "\\r")
    .replace(/\n/g, "\\n");
}

function quoteTsKey(name: string): string {
  return /^[a-zA-Z_$][a-zA-Z0-9_$]*$/.test(name) ? name : JSON.stringify(name);
}

export function buildAcroFormSnippets(
  fields: readonly Field[],
  draft: ReadonlyMap<string, FieldValue>,
  filename = "document.pdf",
): CodeSnippetItem[] {
  const activeFields = fields.filter((f) => f.kind !== "SIGNATURE" && f.kind !== "UNSUPPORTED");

  return [
    {
      id: "acro-json-schema",
      label: "JSON Schema",
      hint: "Draft 2020-12 表单字段校验结构",
      language: "json",
      generate: () => {
        const properties: Record<string, Record<string, unknown>> = {};
        const required: string[] = [];
        for (const field of activeFields) {
          const prop: Record<string, unknown> = {
            type: field.kind === "CHECKBOX" ? "boolean" : "string",
            description: `${field.kind}${field.readOnly ? " (readOnly)" : ""}`,
          };
          if (field.maxLength && field.maxLength > 0) prop.maxLength = field.maxLength;
          if ((field.kind === "SELECT" || field.kind === "RADIO") && field.options.length > 0) {
            prop.enum = field.options.map((o) => o.value);
          }
          properties[field.fullName] = prop;
          if (field.required) required.push(field.fullName);
        }
        return JSON.stringify(
          {
            $schema: "https://json-schema.org/draft/2020-12/schema",
            title: filename,
            type: "object",
            properties,
            ...(required.length > 0 ? { required } : {}),
          },
          null,
          2,
        );
      },
    },
    {
      id: "acro-ts",
      label: "TypeScript Interface",
      hint: "前端表单数据结构与选项联合类型",
      language: "typescript",
      generate: () => {
        const lines = ["export interface PdfFormPayload {"];
        for (const field of activeFields) {
          const optional = field.required ? "" : "?";
          let tsType = "string";
          if (field.kind === "CHECKBOX") {
            tsType = "boolean";
          } else if (
            (field.kind === "SELECT" || field.kind === "RADIO") &&
            field.options.length > 0
          ) {
            tsType = field.options.map((o) => JSON.stringify(o.value)).join(" | ");
          }
          lines.push(`  ${quoteTsKey(field.fullName)}${optional}: ${tsType};`);
        }
        lines.push("}");
        return lines.join("\n");
      },
    },
    {
      id: "acro-java-record",
      label: "Java Record DTO",
      hint: "Java 21+ 不可变数据载体",
      language: "java",
      generate: () => {
        const idMap = makeUniqueIdentifiers(activeFields.map((f) => f.fullName));
        if (activeFields.length === 0) {
          return "public record PdfFormPayload() {}";
        }
        const components = activeFields.map((field) => {
          const javaType = field.kind === "CHECKBOX" ? "boolean" : "String";
          const javaName = idMap.get(field.fullName) ?? "field";
          const comment =
            javaName !== field.fullName ? `    // PDF field: ${field.fullName}\n` : "";
          return `${comment}    ${javaType} ${javaName}`;
        });
        return `public record PdfFormPayload(\n${components.join(",\n")}\n) {}`;
      },
    },
    {
      id: "acro-curl",
      label: "cURL (/api/v1/pdf/edit)",
      hint: "携带当前草稿变更的接口联调命令",
      language: "bash",
      generate: () => {
        const editableChanges =
          draft.size > 0
            ? [...draft].map(([fullName, value]) => ({ fullName, value }))
            : activeFields
                .filter((f) => !f.readOnly)
                .slice(0, 10)
                .map((f) => ({
                  fullName: f.fullName,
                  value: f.value ?? (f.kind === "CHECKBOX" ? false : ""),
                }));
        const payload = JSON.stringify({ changes: editableChanges });
        return [
          "curl -X POST http://localhost:8080/api/v1/pdf/edit \\",
          `  -F "file=@${filename};type=application/pdf" \\`,
          `  -F 'changes=${payload.replace(/'/g, "'\\''")};type=application/json' \\`,
          "  --output edited.pdf",
        ].join("\n");
      },
    },
    {
      id: "acro-itext",
      label: "iText 9 Java 填充片段",
      hint: "PdfAcroForm 字段写回示例",
      language: "java",
      generate: () => {
        const lines = [
          "try (PdfDocument pdfDoc = new PdfDocument(new PdfReader(srcPath), new PdfWriter(destPath))) {",
          "    PdfAcroForm form = PdfAcroForm.getAcroForm(pdfDoc, false);",
          "    if (form != null) {",
        ];
        const targets = activeFields.filter((f) => !f.readOnly).slice(0, 20);
        for (const field of targets) {
          const val = draft.get(field.fullName) ?? field.value;
          const strVal = typeof val === "boolean" ? (val ? "Yes" : "Off") : String(val ?? "");
          lines.push(
            `        var f = form.getField("${escapeJavaString(field.fullName)}"); if (f != null) f.setValue("${escapeJavaString(strVal)}");`,
          );
        }
        lines.push("    }", "}");
        return lines.join("\n");
      },
    },
  ];
}

export function buildXfaSnippets(xfa: PdfXfaResult, filename = "xfa-form.pdf"): CodeSnippetItem[] {
  const fields: readonly XfaTemplateField[] = xfa.templateFields ?? [];
  const entries = xfa.entries ?? [];
  const items =
    fields.length > 0
      ? fields.map((f) => ({
          name: f.name || f.somPath,
          path: f.somPath,
          kind: f.uiKind,
          bindRef: f.bindRef,
          defaultValue: f.defaultValue,
        }))
      : entries.map((e) => ({
          name: e.name || e.path,
          path: e.path,
          kind: "textEdit",
          bindRef: e.path,
          defaultValue: e.value,
        }));

  return [
    {
      id: "xfa-json-schema",
      label: "JSON Schema",
      hint: "基于 XFA 模板字段或数据节点推导",
      language: "json",
      generate: () => {
        const properties: Record<string, Record<string, unknown>> = {};
        for (const item of items) {
          properties[item.name] = {
            type: item.kind === "checkButton" ? "boolean" : "string",
            description: item.bindRef ? `bindRef: ${item.bindRef}` : `SOM: ${item.path}`,
          };
        }
        return JSON.stringify(
          {
            $schema: "https://json-schema.org/draft/2020-12/schema",
            title: filename,
            type: "object",
            properties,
          },
          null,
          2,
        );
      },
    },
    {
      id: "xfa-ts",
      label: "TypeScript Interface",
      hint: "XFA 数据结构定义",
      language: "typescript",
      generate: () => {
        const lines = ["export interface XfaFormPayload {"];
        for (const item of items) {
          const tsType = item.kind === "checkButton" ? "boolean" : "string";
          lines.push(`  ${quoteTsKey(item.name)}?: ${tsType};`);
        }
        lines.push("}");
        return lines.join("\n");
      },
    },
    {
      id: "xfa-java-record",
      label: "Java Record DTO",
      hint: "Java 21+ 数据映射模型",
      language: "java",
      generate: () => {
        const idMap = makeUniqueIdentifiers(items.map((i) => i.name));
        if (items.length === 0) return "public record XfaFormPayload() {}";
        const components = items.map((item) => {
          const javaType = item.kind === "checkButton" ? "boolean" : "String";
          const javaName = idMap.get(item.name) ?? "field";
          const note = item.bindRef ? ` // bind: ${item.bindRef}` : "";
          return `    ${javaType} ${javaName}${note ? "\n" + note : ""}`;
        });
        return `public record XfaFormPayload(\n${components.join(",\n")}\n) {}`;
      },
    },
    {
      id: "xfa-binding-json",
      label: "模板绑定映射 JSON",
      hint: "SOM 路径、bindMatch 与 bindRef 汇总",
      language: "json",
      generate: () =>
        JSON.stringify(
          fields.map((f) => ({
            nodePath: f.nodePath,
            somPath: f.somPath,
            name: f.name,
            bindMatch: f.bindMatch,
            bindRef: f.bindRef,
            dataPattern: f.dataPattern,
          })),
          null,
          2,
        ),
    },
  ];
}

export function buildPlacementSnippets(
  placement: SignaturePlacement,
  pageSize?: { width: number; height: number },
): CodeSnippetItem[] {
  const [x1, y1, x2, y2] = placement.rect;
  const minX = Number(Math.min(x1, x2).toFixed(2));
  const minY = Number(Math.min(y1, y2).toFixed(2));
  const maxX = Number(Math.max(x1, x2).toFixed(2));
  const maxY = Number(Math.max(y1, y2).toFixed(2));
  const width = Number((maxX - minX).toFixed(2));
  const height = Number((maxY - minY).toFixed(2));

  return [
    {
      id: "place-pt-json",
      label: "PDF 坐标 JSON (pt)",
      hint: "左下角原点 [xMin, yMin, xMax, yMax]",
      language: "json",
      generate: () =>
        JSON.stringify(
          {
            pageIndex: placement.pageIndex,
            pageNumber: placement.pageIndex + 1,
            rect: [minX, minY, maxX, maxY],
            width,
            height,
          },
          null,
          2,
        ),
    },
    {
      id: "place-pct-json",
      label: "页面百分比坐标 JSON",
      hint: pageSize
        ? `基于页宽 ${pageSize.width.toFixed(1)}×${pageSize.height.toFixed(1)}pt`
        : "相对页面归一化比例",
      language: "json",
      generate: () => {
        const pw = pageSize && pageSize.width > 0 ? pageSize.width : 595.28;
        const ph = pageSize && pageSize.height > 0 ? pageSize.height : 841.89;
        return JSON.stringify(
          {
            pageNumber: placement.pageIndex + 1,
            pageWidthPt: Number(pw.toFixed(2)),
            pageHeightPt: Number(ph.toFixed(2)),
            leftPercent: Number(((minX / pw) * 100).toFixed(2)),
            bottomPercent: Number(((minY / ph) * 100).toFixed(2)),
            widthPercent: Number(((width / pw) * 100).toFixed(2)),
            heightPercent: Number(((height / ph) * 100).toFixed(2)),
          },
          null,
          2,
        );
      },
    },
    {
      id: "place-itext",
      label: "iText 9 Rectangle Java",
      hint: "SignerProperties 定位参数",
      language: "java",
      generate: () =>
        [
          `Rectangle signRect = new Rectangle(${minX}f, ${minY}f, ${width}f, ${height}f);`,
          `SignerProperties props = new SignerProperties()`,
          `    .setPageNumber(${placement.pageIndex + 1})`,
          `    .setPageRect(signRect);`,
        ].join("\n"),
    },
    {
      id: "place-curl",
      label: "cURL (mock-stamp)",
      hint: "使用当前坐标执行模拟盖章",
      language: "bash",
      generate: () => {
        const opts = JSON.stringify({
          locateMode: "PLACEMENT",
          placement: {
            pageIndex: placement.pageIndex,
            rect: [minX, minY, maxX, maxY],
          },
          attachSignature: true,
        });
        return [
          "curl -X POST http://localhost:8080/api/v1/pdf/mock-stamp \\",
          '  -F "file=@document.pdf;type=application/pdf" \\',
          `  -F 'options=${opts};type=application/json' \\`,
          "  --output stamped.pdf",
        ].join("\n");
      },
    },
  ];
}
