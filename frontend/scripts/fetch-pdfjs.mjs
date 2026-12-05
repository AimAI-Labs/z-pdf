import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";
import {
  copyFileSync,
  cpSync,
  createReadStream,
  createWriteStream,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  renameSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { dirname, resolve } from "node:path";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";
import { fileURLToPath } from "node:url";

const frontendDir = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const manifest = JSON.parse(
  readFileSync(resolve(frontendDir, "vendor/pdfjs.release.json"), "utf8"),
);
const target = resolve(frontendDir, manifest.targetDir);
const marker = ".verified-display-sha256";
const xfaStylesheet = "web/xfa-layer.css";
const material = [
  "LICENSE",
  "build/pdf.mjs",
  "build/pdf.worker.mjs",
  "build/pdf.renderer.mjs",
  "web/cmaps",
  "web/iccs",
  "web/standard_fonts",
  "web/wasm",
];

if (
  existsSync(resolve(target, marker)) &&
  existsSync(resolve(target, xfaStylesheet)) &&
  material.every((entry) => existsSync(resolve(target, entry))) &&
  readFileSync(resolve(target, marker), "utf8").trim() === manifest.sha256
) {
  console.log(`[pdfjs] 已就绪 ${manifest.version}`);
  process.exit(0);
}

const work = mkdtempSync(resolve(frontendDir, ".pdfjs-tmp-"));
const localArchive = process.env.PDFJS_ARCHIVE_PATH;
const archive = resolve(work, manifest.filename);

try {
  if (localArchive) {
    copyFileSync(resolve(localArchive), archive);
  } else {
    const url = new URL(process.env.PDFJS_DOWNLOAD_URL || manifest.url);
    if (url.protocol !== "https:") throw new Error("PDF.js 制品下载须使用 HTTPS");
    const response = await fetch(url, { redirect: "follow", signal: AbortSignal.timeout(60_000) });
    if (!response.ok || !response.body)
      throw new Error(`PDF.js 下载失败（HTTP ${response.status}）`);
    await pipeline(Readable.fromWeb(response.body), createWriteStream(archive, { flags: "wx" }));
  }

  const digest = createHash("sha256");
  for await (const chunk of createReadStream(archive)) digest.update(chunk);
  if (digest.digest("hex") !== manifest.sha256) throw new Error("PDF.js 归档 SHA-256 与清单不符");

  const unpacked = resolve(work, "unpacked");
  mkdirSync(unpacked);
  if (process.platform === "win32") {
    execFileSync(
      "pwsh",
      [
        "-NoProfile",
        "-Command",
        `Expand-Archive -LiteralPath '${archive.replaceAll("'", "''")}' -DestinationPath '${unpacked.replaceAll("'", "''")}'`,
      ],
      { stdio: "inherit" },
    );
  } else {
    execFileSync("unzip", ["-q", archive, "-d", unpacked], { stdio: "inherit" });
  }

  const prepared = resolve(work, "display");
  for (const entry of material) {
    const destination = resolve(prepared, entry);
    mkdirSync(dirname(destination), { recursive: true });
    cpSync(resolve(unpacked, entry), destination, {
      recursive: true,
      errorOnExist: true,
      force: false,
    });
  }
  // The release bundles the XFA stylesheet into viewer.css. Keep only the XFA rules.
  const viewerCss = readFileSync(resolve(unpacked, "web/viewer.css"), "utf8");
  const xfaStart = viewerCss.indexOf("\n:root {\n  --xfa-unfocused-field-background:");
  const xfaEnd = viewerCss.indexOf("\n.toggle-button {", xfaStart);
  const licenseEnd = viewerCss.indexOf("*/");
  if (xfaStart < 0 || xfaEnd <= xfaStart || licenseEnd < 0) {
    throw new Error("PDF.js 归档中的 XFA 样式区段无法识别");
  }
  writeFileSync(
    resolve(prepared, xfaStylesheet),
    `${viewerCss.slice(0, licenseEnd + 2)}\n${viewerCss.slice(xfaStart, xfaEnd)}`,
  );
  writeFileSync(resolve(prepared, marker), `${manifest.sha256}\n`);
  mkdirSync(dirname(target), { recursive: true });
  rmSync(target, { recursive: true, force: true });
  try {
    renameSync(prepared, target);
  } catch (error) {
    if (error?.code !== "EPERM" && error?.code !== "EBUSY" && error?.code !== "EXDEV") throw error;
    cpSync(prepared, target, { recursive: true, force: true });
  }
  console.log(`[pdfjs] 已准备同源预览资源 ${manifest.version}`);
} finally {
  rmSync(work, { recursive: true, force: true });
}
