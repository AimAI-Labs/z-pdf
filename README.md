# ZPDF 无状态 PDF 处理工作台

ZPDF 以单 JAR 提供同源页面、无状态 PDF 处理 API 和离线 PDF.js 预览。**系统不连接数据库、不在服务端持久化保存任何业务 PDF 文档或记录**：
- **服务端边界**：仅在请求级临时工作区（`PdfTempWorkspace`）中流式处理并在请求结束时立即删除；可选开启基于内容 SHA-256 的短期本地磁盘缓存（`PdfCacheStore`，默认 TTL 24 小时、容量上限 512 MiB，到期或超限自动淘汰，可通过 `APP_CACHE_ENABLED=false` 关闭）以跳过重复上传。
- **浏览器端边界**：文档工作台（`/`）的 PDF 字节与表单/模板草稿仅保存在当前页面内存中（刷新即释放），PDF ⇄ Base64 转换完全在浏览器本地完成；仅表单控件拼装器（`/composer`）将用户主动保存的项目文件夹与可复用控件元数据保存在浏览器本地 `IndexedDB`（支持一键清空），`localStorage` 仅保存主题与侧栏宽度等 UI 偏好。

架构说明见 [开发总纲](docs/00-开发总纲.md) 与 [接口契约](docs/03-接口契约.md)。

## 核心能力与接口

业务接口统一挂载于 `/api/v1`（PDF 上传上限 25 MiB、最多 150 页；`/api/v1/pdf/*` 均支持通过 `file` 上传或传 `cacheKey` 复用短期磁盘缓存）：

| 接口 | 输入 | 输出 | 说明 |
|---|---|---|---|
| `POST /api/v1/pdf/inspect` | `file` 或 `cacheKey` | JSON | 返回页数、SHA-256、格式（`ACROFORM`/`XFA`/`HYBRID_XFA`/`PLAIN`）、签名状态、AcroForm 字段、坐标与能力位 |
| `POST /api/v1/pdf/stream` | `file` 或 `cacheKey` | JSON | 提取逐页图形/文本/线框/注释事件（`TEXT`/`IMAGE`/`LINE`/`PATH`/`ANNOTATION`/`WIDGET`/`SHADING`/`XOBJECT`）与解码后原始 Content Stream |
| `POST /api/v1/pdf/xfa` | `file` 或 `cacheKey` | JSON | 安全解析 `/AcroForm/XFA` 数据 XML、数据条目、原始分包与模板字段绑定信息 |
| `POST /api/v1/pdf/xfa/template` | `file` 或 `cacheKey` + `changes` (JSON, ≤ 256 KiB) | `application/pdf` | 修改 XFA `template` 分包中的字段名、`bind`（`once`/`dataRef`/`global`/`none`）、`picture` 与默认值，校验后返回新 PDF |
| `POST /api/v1/pdf/edit` | `file` 或 `cacheKey` + `changes` (JSON, ≤ 64 KiB) | `application/pdf` | iText 增量回写 AcroForm（1~100 项）并重开校验外观与值，流式返回修改后的 PDF |
| `POST /api/v1/pdf/sign` | `file` 或 `cacheKey` + 可选 `placement` (JSON, ≤ 64 KiB) | `application/pdf` | 调用 `SigningGateway` 并强制经结构复检与指定 `SigningVerifier` 验签 `PASSED` 后返回已签 PDF |
| `POST /api/v1/pdf/mock-stamp` | `file` 或 `cacheKey` + 可选 `options` (JSON) + 可选 `sealImage` (≤ 2 MiB) | `application/pdf` | 无状态模拟盖章（支持未签名域/关键字/坐标/末页定位、单页或全页印章、可选自签名 CMS 数字签名） |
| `POST /api/v1/pdf/verify` | `file` 或 `cacheKey` | JSON | 返回签名状态（`UNSIGNED`/`SIGNATURE_DETECTED`/`INTEGRITY_ONLY`/`VERIFIED`/`REJECTED`/`VERIFIER_UNAVAILABLE`）与本地/外部验签详情 |
| `POST /api/v1/composer/parse` | `file` + 可选 `mode`（`AUTO`/`TABLE_CELLS`） | JSON | 拆解 AcroForm、XFA、版面排版或闭合表格区块，输出控件元数据供拼装器复用 |
| `POST /api/v1/composer/export` | JSON `ComposeRequest`（≤ 2 MiB，最多 50 页 / 500 控件） | `application/pdf` | 根据拼装画布页面与控件配置生成标准 AcroForm PDF |
| `GET /api/v1/system/health` | 无 | JSON | 返回服务状态与能力开关（`writeEnabled`、`signingEnabled`、`acceptsPlacement`、`cacheEnabled`、`cacheTtlSeconds`） |

前端核心路由与工具：
- **`/`（文档工作台）**：本地打开/拖拽 PDF、离线 PDF.js 预览（缩放、页码跳转、坐标参考线与右击固定、闪烁高亮定位、加载骨架屏与类型提示）、AcroForm 字段编辑、Content Stream 检查器与跨页关键字排查、XFA 检查与模板绑定编辑导出、模拟盖章与本地/外部验签、右侧栏宽度拖拽调节（`localStorage` 持久化）。
- **`/composer`（表单控件拼装器）**：内置预设与项目控件库（浏览器端 `IndexedDB` 存储，支持文件夹管理与一键清空数据库）、PDF 模板拆解与参考底图对照、多页画布编辑并导出标准 AcroForm PDF。
- **`/?tool=base64`（`/tools/base64` 重定向至工作台抽屉）**：纯浏览器本地 PDF ⇄ Base64 / Data URL 互转（上限 8 MiB，内置 Monaco 文本编辑器，不上传服务端、不落本地存储）。

## 本地开发（零数据库依赖）

1. 安装由 `mise.toml` 锁定的工具链（Temurin JDK 25、mvnd 1.0.6、Node 24.18.1、pnpm 12.26.0），准备前端依赖与离线 PDF.js 资产（内网可通过 `PDFJS_ARCHIVE_PATH` 或 `PDFJS_DOWNLOAD_URL` 指定经批准归档）：

```sh
mise trust
mise install --locked --jobs 1
mise exec -- pnpm install --frozen-lockfile --strict-peer-dependencies
mise exec -- pnpm prepare:pdfjs
```

2. 可选：复制 `backend/src/main/resources/application-local.yml.example` 为 `backend/src/main/resources/application-local.yml`（已被 `.gitignore` 忽略且在 `-Pdist` 打包时自动排除），按需配置 `app.pdf.font-path`（用于 AcroForm/表单拼装器中文嵌入字体与模拟公章字体）、`app.cache.*` 或本地模拟签章参数。未设置任何配置时，后端直接开箱启动，使用系统临时目录的 `zpdf-work`（请求结束立即清理）与 `zpdf-cache`（默认 TTL 24 小时定时清理）。
3. 启动前后端：
   - Windows：在仓库根目录运行 `.\dev.ps1`。任一服务已运行时会重启前后端，当前控制台会实时显示构建和两端的运行日志。按 `Ctrl+C` 或关闭控制台会停止两个服务。
   - 后端：在 `backend/` 运行 `mise exec -- mvnd spring-boot:run`
   - 前端：在仓库根目录运行 `mise exec -- pnpm dev:frontend`
   - 就绪探针：`/actuator/health/readiness`（包含 `readinessState` 与 `pdfTempWorkspace`）

## 中文字体、缓存与签章配置

- **中文回填与拼装字体**：AcroForm 中文字段写入需要通过 `APP_PDF_FONT_PATH`（或 `app.pdf.font-path`）指向经批准可嵌入的 TTF/OTF 字体文件；表单拼装器导出在未配置自定义字体时会自动回退至 iText `STSong-Light`（`UniGB-UCS2-H`），再次回退至 `HELVETICA`。
- **短期磁盘缓存**：`APP_CACHE_ENABLED`（默认 `true`）、`APP_CACHE_DIR`（默认 `${java.io.tmpdir}/zpdf-cache`）、`APP_CACHE_TTL`（默认 `24h`）、`APP_CACHE_CLEANUP_CRON`（默认 `0 */10 * * * *`）、`APP_CACHE_MAX_TOTAL_BYTES`（默认 `536870912`，即 512 MiB）。
- **签章与验签**：外部签章默认关闭。接入真实签章平台时实现 `SigningGateway` 与配对的 `SigningVerifier`，并通过 `APP_SIGNING_ENABLED=true` 与 `APP_SIGNING_PROVIDER=<key>` 启用。未配置外部 `SigningVerifier` 时，`/api/v1/pdf/verify` 自动使用内置 `LocalPdfSignatureVerifier` 执行离线密码学完整性校验与本地信任链检查（可通过 `APP_SIGNING_TRUST_STORE_PATH` 指定附加信任库/证书，不发起外网 OCSP/CRL 请求）。
- **本地模拟签章**：非 `prod` 环境下可配置 `APP_SIGNING_ENABLED=true`、`APP_SIGNING_PROVIDER=mock`，通过 `APP_SIGNING_MOCK_OUTCOME` 选择 `TIMEOUT`、`NOT_EXECUTED`、`UNVERIFIED_RESULT`、`VERIFIER_UNAVAILABLE` 或 `VERIFIED_DEMO`。`MockSigningPlatform` 在 `prod` profile 下不可用。
- **桌面自启浏览器**：配置 `APP_OPEN_BROWSER=true`（`app.desktop.open-browser=true`）时，`DesktopBrowserLauncher` 会在 Windows 桌面环境服务就绪后自动打开默认浏览器访问本地地址。

## 质量校验与单 JAR 发布

```sh
mise exec -- pnpm check:frontend
mise exec -- pnpm typecheck:frontend
mise exec -- pnpm test:frontend
mise exec -- pnpm prepare:pdfjs
mise exec -- pnpm build:frontend
cd backend
mise exec -- mvnd -Pdist "-Dzpdf.build.revision=$(git rev-parse HEAD)" clean verify
cd ..
mise exec -- deploy/verify-jar.sh backend/target/zpdf-core.jar backend/target/zpdf-core.release.txt > backend/target/zpdf-core.jar.sha256
```

产物为 `backend/target/zpdf-core.jar`，可直接配合 [环境变量样例](deploy/app.env.example) 与 [systemd 配置](deploy/zpdf-core.service) 单进程部署，或通过 `deploy/package-win.ps1` 构建 Windows 桌面包，无需数据库与外置业务存储卷备份。
