import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";
import { copyFileSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = dirname(fileURLToPath(import.meta.url));
const frontendDir = resolve(__dirname, "..");
const manifestPath = resolve(frontendDir, "vendor/pdfjs.release.json");
const manifest = JSON.parse(readFileSync(manifestPath, "utf8"));

const targetDir = resolve(frontendDir, manifest.targetDir);
const markerPath = resolve(targetDir, ".verified-sha256");

if (existsSync(markerPath) && readFileSync(markerPath, "utf8").trim() === manifest.sha256) {
  console.log(`[pdfjs] 已就绪且 SHA-256 校验匹配: ${targetDir}`);
  process.exit(0);
}

const tmpDir = resolve(frontendDir, ".pdfjs-tmp");
const zipPath = resolve(tmpDir, manifest.filename);
mkdirSync(tmpDir, { recursive: true });

try {
  const localArchive = process.env.PDFJS_ARCHIVE_PATH;
  const downloadUrl = process.env.PDFJS_DOWNLOAD_URL || manifest.url;

  if (localArchive) {
    console.log(`[pdfjs] 从本地归档复制: ${localArchive}`);
    copyFileSync(localArchive, zipPath);
  } else {
    console.log(`[pdfjs] 下载 ${downloadUrl} ...`);
    const response = await fetch(downloadUrl, { redirect: "follow" });
    if (!response.ok) {
      throw new Error(`下载失败: HTTP ${response.status} ${response.statusText}`);
    }
    const buffer = Buffer.from(await response.arrayBuffer());
    writeFileSync(zipPath, buffer);
  }

  const actualHash = createHash("sha256").update(readFileSync(zipPath)).digest("hex");
  if (actualHash !== manifest.sha256) {
    throw new Error(`SHA-256 校验失败！预期 ${manifest.sha256}，实际 ${actualHash}`);
  }
  console.log(`[pdfjs] SHA-256 校验通过: ${actualHash}`);

  rmSync(targetDir, { recursive: true, force: true });
  mkdirSync(targetDir, { recursive: true });

  if (process.platform === "win32") {
    execFileSync(
      "pwsh",
      [
        "-NoProfile",
        "-Command",
        `Expand-Archive -LiteralPath '${zipPath.replace(/'/g, "''")}' -DestinationPath '${targetDir.replace(/'/g, "''")}' -Force`,
      ],
      { stdio: "inherit" },
    );
  } else {
    execFileSync("unzip", ["-qo", zipPath, "-d", targetDir], { stdio: "inherit" });
  }

  writeFileSync(markerPath, `${actualHash}\n`, "utf8");
  console.log(`[pdfjs] 已解包至 ${targetDir}`);
} finally {
  rmSync(tmpDir, { recursive: true, force: true });
}
