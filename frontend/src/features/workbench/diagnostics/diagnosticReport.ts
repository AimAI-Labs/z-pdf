import { formatBytes } from "@/lib/format";
import type {
  InspectResult,
  PdfLayersResult,
  PdfPreflightResult,
  PdfResourcesResult,
  VerifyResult,
} from "../api";

export const diagnosticLabels = {
  preflight: "预检",
  resources: "资源审计",
  layers: "修订层",
  verify: "签章验签",
};
export type DiagnosticSection = keyof typeof diagnosticLabels;
export const diagnosticSections = Object.keys(diagnosticLabels) as DiagnosticSection[];

export interface DiagnosticReportInput {
  failed?: DiagnosticSection[];
  inspected: InspectResult;
  filename: string;
  includeOriginalFilename: boolean;
  preflight?: PdfPreflightResult;
  resources?: PdfResourcesResult;
  layers?: PdfLayersResult;
  verify?: VerifyResult;
}

function coverage(input: DiagnosticReportInput): string {
  return diagnosticSections
    .map((key) => {
      const state = input[key] ? "已完成" : input.failed?.includes(key) ? "加载失败" : "未请求";
      return `${diagnosticLabels[key]}（${state}）`;
    })
    .join(" · ");
}

function resolveSafeFilename(input: DiagnosticReportInput): string {
  const hashPrefix = input.inspected.sha256.slice(0, 12) || "unknown";
  if (!input.includeOriginalFilename) {
    return `document-${hashPrefix}.pdf (已脱敏)`;
  }
  const clean = input.filename.replace(/[\r\n]/g, " ").trim();
  return clean || `document-${hashPrefix}.pdf`;
}

function escapeHtml(raw: string): string {
  return raw
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function escapeMdCell(raw: string): string {
  return raw.replace(/\|/g, "\\|").replace(/[\r\n]+/g, " ");
}

export function buildDiagnosticMarkdown(input: DiagnosticReportInput): string {
  const { inspected, preflight, resources, layers, verify } = input;
  const generatedAt = new Date().toISOString();
  const safeName = resolveSafeFilename(input);
  const ver = inspected.versionInfo;

  const lines: string[] = [];
  lines.push("# ZPDF 脱敏排障诊断报告");
  lines.push("");
  lines.push(
    "> 本报告仅包含结构、字体、体积、预检、修订层与签章验签技术元数据，已自动剔除所有表单字段值、XFA 业务数据、页面正文及文档标题/作者等敏感信息。",
  );
  lines.push("");

  lines.push(coverage(input), "");
  lines.push("## 1. 文档摘要");
  lines.push("");
  lines.push("| 项目 | 值 |");
  lines.push("|---|---|");
  lines.push(`| 文档标识 | ${escapeMdCell(safeName)} |`);
  lines.push(`| SHA-256 | \`${inspected.sha256}\` |`);
  lines.push(`| 文件大小 | ${formatBytes(inspected.byteLength)} (${inspected.byteLength} bytes) |`);
  lines.push(`| 页数 / 格式 | ${inspected.pageCount} 页 / \`${inspected.format}\` |`);
  lines.push(
    `| PDF 版本 / 标准 | ${ver?.effectiveVersion ?? "未知"} (${ver?.standardLabel ?? "—"}) |`,
  );
  lines.push(`| 合规 / XFA | ${ver?.conformance ?? "—"} / ${ver?.xfaVersion ?? "—"} |`);
  lines.push(
    `| 交叉引用 / 线性化 | ${ver?.crossRefType ?? "—"} / ${ver?.linearized ? "是" : "否"} |`,
  );
  lines.push(
    `| 生成器 (Producer / Creator) | ${escapeMdCell(ver?.producer ?? "—")} / ${escapeMdCell(ver?.creator ?? "—")} |`,
  );
  lines.push(`| 字段总数（仅结构计数） | ${inspected.fields.length} |`);
  lines.push(`| 报告生成时间 (UTC) | ${generatedAt} |`);
  lines.push("");

  if (preflight) {
    lines.push("## 2. 预检清单 (Preflight)");
    lines.push("");
    lines.push(
      `- 健康分：**${preflight.score} / 100**（失败 ${preflight.failCount} · 警告 ${preflight.warnCount} · 通过 ${preflight.passCount}）`,
    );
    lines.push("");
    lines.push("| 严重度 | 分类 | 检查项 | 说明与建议 |");
    lines.push("|---|---|---|---|");
    for (const item of preflight.items) {
      const note = item.suggestion ? `${item.detail} 建议：${item.suggestion}` : item.detail;
      lines.push(
        `| ${item.severity} | ${item.category} | ${escapeMdCell(item.title)} | ${escapeMdCell(note)} |`,
      );
    }
    lines.push("");
  }

  if (verify) {
    lines.push("## 3. 签名与验签对照");
    lines.push("");
    lines.push(
      `- 验签结论：**${verify.state}**（模式：\`${verify.mode}\`，检测时间：${verify.checkedAt}）`,
    );
    if (verify.signatures.length > 0) {
      lines.push("");
      lines.push(
        "| 签名域 | 摘要/加密算法 | 覆盖全文件 | 证书状态 | 原始 SubFilter / ByteRange / 时间源 |",
      );
      lines.push("|---|---|---|---|---|");
      for (const sig of verify.signatures) {
        const raw = sig.rawDetails;
        const algo =
          [sig.digestAlgorithm, sig.encryptionAlgorithm].filter(Boolean).join(" / ") || "—";
        const rawText = raw
          ? `${raw.subFilter ?? "—"} · BR[${raw.byteRange.join(",")}] · ${raw.signingTimeSource}`
          : "—";
        lines.push(
          `| ${escapeMdCell(sig.fieldName)} | ${escapeMdCell(algo)} | ${sig.coversWholeDocument ? "是" : "否"} | ${sig.certificateStatus} | ${escapeMdCell(rawText)} |`,
        );
      }
    }
    lines.push("");
  }

  if (layers) {
    lines.push("## 4. 增量修订层拓扑");
    lines.push("");
    if (layers.historyTruncated)
      lines.push("> 仅列出最新连续修订，首层为可用历史起点，更早修订未分析。");
    lines.push(
      `- 已分析修订层数：**${layers.revisionCount}**，总计 ${formatBytes(layers.totalBytes)}`,
    );
    lines.push("");
    lines.push("| 层序 | 类型 | 增量大小 | 累计大小 | 页数 | 交叉引用 | 变更对象数 |");
    lines.push("|---|---|---|---|---|---|---|");
    for (const rev of layers.revisions) {
      lines.push(
        `| #${rev.revision} | ${escapeMdCell(rev.label)} (\`${rev.kind}\`) | +${formatBytes(rev.deltaBytes)} | ${formatBytes(rev.cumulativeBytes)} | ${rev.pageCount} | ${rev.xrefType ?? "—"} | ${rev.changedObjectCount} |`,
      );
    }
    lines.push("");
  }

  if (resources) {
    lines.push("## 5. 字体与体积组成审计");
    lines.push("");
    lines.push("### 体积分布");
    lines.push("");
    lines.push("| 类别 | 对象数 | 压缩后 | 占总文件比例 |");
    lines.push("|---|---|---|---|");
    for (const bucket of resources.buckets) {
      const pct =
        resources.fileBytes > 0
          ? ((bucket.compressedBytes / resources.fileBytes) * 100).toFixed(1)
          : "0.0";
      lines.push(
        `| ${escapeMdCell(bucket.label)} | ${bucket.objectCount} | ${formatBytes(bucket.compressedBytes)} | ${pct}% |`,
      );
    }
    lines.push("");

    if (resources.fonts.length > 0) {
      lines.push("### 字体清单");
      lines.push("");
      lines.push("| 字体名 | 类型 | 嵌入 | 子集 | ToUnicode | 出现页数 |");
      lines.push("|---|---|---|---|---|---|");
      for (const font of resources.fonts) {
        lines.push(
          `| ${escapeMdCell(font.name)} | ${font.subtype} | ${font.embedded ? "是" : font.standard14 ? "Std14" : "否"} | ${font.subset ? "是" : "否"} | ${font.hasToUnicode ? "有" : "**缺**"} | ${font.pageCount} |`,
        );
      }
      lines.push("");
    }

    if (resources.topObjects.length > 0) {
      lines.push("### Top 最大流对象");
      lines.push("");
      lines.push("| 对象号 | 类别 | Subtype | 压缩后 | 解压后 |");
      lines.push("|---|---|---|---|---|");
      for (const obj of resources.topObjects) {
        lines.push(
          `| \`${obj.objRef}\` | ${obj.category} | ${obj.subtype ?? "—"} | ${formatBytes(obj.compressedBytes)} | ${formatBytes(obj.uncompressedBytes)} |`,
        );
      }
      lines.push("");
    }
  }

  return lines.join("\n");
}

export function buildDiagnosticHtml(input: DiagnosticReportInput): string {
  const { inspected, preflight, resources, layers, verify } = input;
  const generatedAt = new Date().toISOString();
  const safeName = resolveSafeFilename(input);
  const ver = inspected.versionInfo;

  const badge = (text: string, tone: "ok" | "warn" | "fail" | "neutral" = "neutral") =>
    `<span class="badge badge-${tone}">${escapeHtml(text)}</span>`;

  const sevTone = (sev: string) => (sev === "FAIL" ? "fail" : sev === "WARN" ? "warn" : "ok");

  const preflightHtml = preflight
    ? `<section>
        <h2>2. 预检清单 (Preflight) — 健康分 ${preflight.score}/100</h2>
        <p class="muted">失败 ${preflight.failCount} · 警告 ${preflight.warnCount} · 通过 ${preflight.passCount}</p>
        <table>
          <thead><tr><th>级别</th><th>分类</th><th>检查项</th><th>说明与建议</th></tr></thead>
          <tbody>
            ${preflight.items
              .map(
                (i) =>
                  `<tr>
                    <td>${badge(i.severity, sevTone(i.severity))}</td>
                    <td><code>${escapeHtml(i.category)}</code></td>
                    <td><strong>${escapeHtml(i.title)}</strong></td>
                    <td>${escapeHtml(i.detail)}${i.suggestion ? `<br><span class="muted">建议：${escapeHtml(i.suggestion)}</span>` : ""}</td>
                  </tr>`,
              )
              .join("")}
          </tbody>
        </table>
      </section>`
    : "";

  const verifyHtml = verify
    ? `<section>
        <h2>3. 签名与验签对照</h2>
        <p>验签结论：${badge(verify.state, verify.state === "VERIFIED" ? "ok" : verify.state === "REJECTED" ? "fail" : "warn")} · 模式 <code>${escapeHtml(verify.mode)}</code> · ${escapeHtml(verify.checkedAt)}</p>
        ${
          verify.signatures.length > 0
            ? `<table>
                <thead><tr><th>签名域</th><th>算法</th><th>全文件覆盖</th><th>证书状态</th><th>原始 SubFilter / ByteRange</th></tr></thead>
                <tbody>
                  ${verify.signatures
                    .map((s) => {
                      const raw = s.rawDetails;
                      return `<tr>
                        <td><code>${escapeHtml(s.fieldName)}</code></td>
                        <td>${escapeHtml([s.digestAlgorithm, s.encryptionAlgorithm].filter(Boolean).join(" / ") || "—")}</td>
                        <td>${s.coversWholeDocument ? "是" : "否"}</td>
                        <td>${escapeHtml(s.certificateStatus)}</td>
                        <td><code>${escapeHtml(raw ? `${raw.subFilter ?? "—"} | BR[${raw.byteRange.join(",")}]` : "—")}</code></td>
                      </tr>`;
                    })
                    .join("")}
                </tbody>
              </table>`
            : `<p class="muted">无签名记录。</p>`
        }
      </section>`
    : "";

  const layersHtml = layers
    ? `<section>
        <h2>4. 增量修订层拓扑（${layers.historyTruncated ? "历史已截断，仅显示最新" : "共"} ${layers.revisionCount} 层 · ${escapeHtml(formatBytes(layers.totalBytes))}）</h2>
        <table>
          <thead><tr><th>层序</th><th>类型</th><th>增量</th><th>累计</th><th>页数</th><th>变更对象</th></tr></thead>
          <tbody>
            ${layers.revisions
              .map(
                (r) =>
                  `<tr>
                    <td>#${r.revision}</td>
                    <td>${escapeHtml(r.label)} (<code>${escapeHtml(r.kind)}</code>)</td>
                    <td>+${escapeHtml(formatBytes(r.deltaBytes))}</td>
                    <td>${escapeHtml(formatBytes(r.cumulativeBytes))}</td>
                    <td>${r.pageCount}</td>
                    <td>${r.changedObjectCount}</td>
                  </tr>`,
              )
              .join("")}
          </tbody>
        </table>
      </section>`
    : "";

  const resourcesHtml = resources
    ? `<section>
        <h2>5. 字体与体积组成审计</h2>
        <h3>体积分布</h3>
        <table>
          <thead><tr><th>类别</th><th>流对象数</th><th>压缩后体积</th><th>占比</th></tr></thead>
          <tbody>
            ${resources.buckets
              .map((b) => {
                const pct =
                  resources.fileBytes > 0
                    ? ((b.compressedBytes / resources.fileBytes) * 100).toFixed(1)
                    : "0.0";
                return `<tr><td>${escapeHtml(b.label)}</td><td>${b.objectCount}</td><td>${escapeHtml(formatBytes(b.compressedBytes))}</td><td>${pct}%</td></tr>`;
              })
              .join("")}
          </tbody>
        </table>
        <h3>字体清单 (${resources.fonts.length})</h3>
        <table>
          <thead><tr><th>字体名称</th><th>类型</th><th>嵌入</th><th>子集</th><th>ToUnicode</th><th>页数</th></tr></thead>
          <tbody>
            ${resources.fonts
              .map(
                (f) =>
                  `<tr>
                    <td><code>${escapeHtml(f.name)}</code></td>
                    <td>${escapeHtml(f.subtype)}</td>
                    <td>${f.embedded ? badge("已嵌入", "ok") : f.standard14 ? badge("Std14") : badge("未嵌入", "warn")}</td>
                    <td>${f.subset ? "是" : "否"}</td>
                    <td>${f.hasToUnicode ? badge("有", "ok") : badge("缺失", "fail")}</td>
                    <td>${f.pageCount}</td>
                  </tr>`,
              )
              .join("")}
          </tbody>
        </table>
      </section>`
    : "";

  return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>ZPDF 脱敏排障诊断报告 - ${escapeHtml(inspected.sha256.slice(0, 12))}</title>
<style>
  :root { color-scheme: light dark; font-family: system-ui, -apple-system, sans-serif; }
  body { max-width: 980px; margin: 28px auto; padding: 0 20px 48px; line-height: 1.55; font-size: 14px; color: #1f2937; background: #fff; }
  @media (prefers-color-scheme: dark) { body { color: #e5e7eb; background: #111827; } th, td { border-color: #374151 !important; } .notice { background: #1f2937 !important; } }
  h1 { font-size: 22px; margin-bottom: 8px; }
  h2 { font-size: 16px; margin: 26px 0 10px; border-bottom: 1px solid #e5e7eb; padding-bottom: 6px; }
  h3 { font-size: 14px; margin: 16px 0 8px; }
  .notice { background: #f3f4f6; padding: 10px 14px; border-radius: 8px; font-size: 12px; }
  .muted { color: #6b7280; font-size: 12px; }
  table { width: 100%; border-collapse: collapse; margin-top: 8px; font-size: 12.5px; }
  th, td { border: 1px solid #e5e7eb; padding: 6px 10px; text-align: left; vertical-align: top; }
  th { background: rgba(127, 127, 127, 0.08); font-weight: 600; }
  code { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; }
  .badge { display: inline-block; padding: 1px 7px; border-radius: 999px; font-size: 11px; font-weight: 600; }
  .badge-ok { background: #dcfce7; color: #166534; }
  .badge-warn { background: #fef3c7; color: #92400e; }
  .badge-fail { background: #fee2e2; color: #991b1b; }
  .badge-neutral { background: #e5e7eb; color: #374151; }
</style>
</head>
<body>
  <h1>ZPDF 脱敏排障诊断报告</h1>
  <p class="notice">本报告仅包含结构、字体、体积、预检、修订层与签章验签技术元数据，已自动剔除表单字段值、XFA 业务数据、页面正文及文档标题/作者等敏感内容。</p>
  <section>
    <p>${escapeHtml(coverage(input))}</p>
    <h2>1. 文档摘要</h2>
    <table>
      <tbody>
        <tr><th>文档标识</th><td>${escapeHtml(safeName)}</td><th>SHA-256</th><td><code>${escapeHtml(inspected.sha256)}</code></td></tr>
        <tr><th>文件大小</th><td>${escapeHtml(formatBytes(inspected.byteLength))} (${inspected.byteLength} bytes)</td><th>页数 / 格式</th><td>${inspected.pageCount} 页 / <code>${escapeHtml(inspected.format)}</code></td></tr>
        <tr><th>PDF 版本</th><td>${escapeHtml(ver?.effectiveVersion ?? "未知")} (${escapeHtml(ver?.standardLabel ?? "—")})</td><th>交叉引用 / 线性化</th><td>${escapeHtml(ver?.crossRefType ?? "—")} / ${ver?.linearized ? "是" : "否"}</td></tr>
        <tr><th>Producer / Creator</th><td>${escapeHtml(ver?.producer ?? "—")} / ${escapeHtml(ver?.creator ?? "—")}</td><th>生成时间 (UTC)</th><td>${escapeHtml(generatedAt)}</td></tr>
      </tbody>
    </table>
  </section>
  ${preflightHtml}
  ${verifyHtml}
  ${layersHtml}
  ${resourcesHtml}
</body>
</html>`;
}
