# ZPDF 无状态 PDF 处理工作台

ZPDF 以单 JAR 提供同源页面、无状态 PDF 处理 API 和离线 PDF.js 预览。**系统不连接数据库、不在服务端持久化保存任何 PDF 文件或文档记录**：前端在浏览器本地打开并渲染 PDF，后端仅负责请求级的 PDF 检验、AcroForm 字段解析、增量编辑写回、同步签章编排与验签，请求结束即清理临时文件。架构说明见 [开发总纲](docs/00-开发总纲.md) 与 [接口契约](docs/03-接口契约.md)。

## 核心能力与接口

所有处理接口均为无状态 `multipart/form-data`（统一前缀 `/api/v1/pdf`，单文件上限 25 MiB、最多 150 页）：

| 接口 | 输入 | 输出 | 说明 |
|---|---|---|---|
| `POST /api/v1/pdf/inspect` | `file` | JSON | 返回页数、SHA-256、格式（`ACROFORM`/`XFA`/`HYBRID_XFA`/`PLAIN`）、签名状态、AcroForm 字段与坐标 |
| `POST /api/v1/pdf/edit` | `file` + `changes` (JSON) | `application/pdf` | iText 增量回写 AcroForm 并重开校验外观与值，流式返回修改后的 PDF |
| `POST /api/v1/pdf/sign` | `file` + 可选 `placement` (JSON) | `application/pdf` | 调用 `SigningGateway` 并强制经结构复检与 `SigningVerifier` 验签通过后返回已签 PDF |
| `POST /api/v1/pdf/verify` | `file` | JSON | 返回签名检测 / 外部验签状态（`UNSIGNED` / `SIGNATURE_DETECTED` / `VERIFIED` / `REJECTED` / `VERIFIER_UNAVAILABLE`） |
| `GET /api/v1/system/health` | 无 | JSON | 返回服务状态与能力开关（`writeEnabled`、`signingEnabled`、`acceptsPlacement`） |

## 本地开发（零数据库依赖）

1. 安装由 `mise.toml` 锁定的工具链（Temurin JDK 25、mvnd、Node、pnpm），准备前端依赖与离线 PDF.js 资产（内网可通过 `PDFJS_ARCHIVE_PATH` 或 `PDFJS_DOWNLOAD_URL` 指定经批准归档）：

```sh
mise trust
mise install --locked --jobs 1
mise exec -- pnpm install --frozen-lockfile --strict-peer-dependencies
mise exec -- pnpm prepare:pdfjs
```

2. 可选：复制 `backend/src/main/resources/application-local.yml.example` 为 `backend/src/main/resources/application-local.yml`（已被 `.gitignore` 忽略且在 `-Pdist` 打包时自动排除），按需配置 `app.pdf.font-path`（用于 AcroForm 中文回填嵌入字体）或本地模拟签章参数。未设置任何配置时，后端直接开箱启动，使用系统临时目录的 `zpdf-work` 并在每次请求结束后立即清理。
3. 启动前后端：
   - 后端：在 `backend/` 运行 `mise exec -- mvnd spring-boot:run`
   - 前端：在仓库根目录运行 `mise exec -- pnpm dev:frontend`
   - 就绪探针：`/actuator/health/readiness`

## 中文字体与签章配置

- **中文回填**：AcroForm 中文字段写入需要通过 `APP_PDF_FONT_PATH`（或 `app.pdf.font-path`）指向经批准可嵌入的 TTF/OTF 字体文件，覆盖所需字符集。
- **签章与验签**：签章默认关闭。接入真实签章平台时实现 `SigningGateway` 与配对的 `SigningVerifier`，并通过 `APP_SIGNING_ENABLED=true` 与 `APP_SIGNING_PROVIDER=<key>` 启用。
- **本地模拟签章**：非 `prod` 环境下可配置 `APP_SIGNING_ENABLED=true`、`APP_SIGNING_PROVIDER=mock`，通过 `APP_SIGNING_MOCK_OUTCOME` 选择 `TIMEOUT`、`NOT_EXECUTED`、`UNVERIFIED_RESULT`、`VERIFIER_UNAVAILABLE` 或 `VERIFIED_DEMO`。`MockSigningPlatform` 在 `prod` profile 下不可用。

## 单 JAR 发布

```sh
mise exec -- pnpm prepare:pdfjs
mise exec -- pnpm build:frontend
cd backend
mise exec -- mvnd -Pdist "-Dzpdf.build.revision=$(git rev-parse HEAD)" clean verify
cd ..
mise exec -- deploy/verify-jar.sh backend/target/zpdf-core.jar backend/target/zpdf-core.release.txt > backend/target/zpdf-core.jar.sha256
```

产物为 `backend/target/zpdf-core.jar`，可直接配合 [环境变量样例](deploy/app.env.example) 与 [systemd 配置](deploy/zpdf-core.service) 单进程部署，无需数据库与外置文件卷备份。
