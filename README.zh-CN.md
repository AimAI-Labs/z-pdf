# ZPDF

[English](README.md) · 简体中文

ZPDF 是一个无状态 PDF 工作台，支持检查、编辑和签署 PDF，以及制作可填写表单。单个 Spring Boot JAR 提供同源 Web 界面和 HTTP API，并内置 PDF.js 资源以支持离线预览。运行时无需数据库或服务端永久文档存储。

## 启动 ZPDF

安装 Java 25 后，运行 `java -jar zpdf-core.jar`，再打开 `http://127.0.0.1:8080/`。Windows x64 用户可解压便携 ZIP 并启动 `z-pdf.exe`，便携包自带 Java 运行时。工作台界面使用简体中文。两种产物均由[发布工作流](.github/workflows/release.yml)生成。

## 核心功能

| 工具 | 功能 |
| --- | --- |
| 文档工作台 `/#/` | 打开或拖入 PDF，预览页面缩略图并查看坐标，检查和编辑 AcroForm 字段，查看 XFA XML 并修改模板绑定。 |
| PDF 检查 | 跨页搜索内容流事件，查看解码后的内容流与 COS 对象树，浏览增量修订和可选内容组（OCG），并结合预检与资源审计导出诊断报告。 |
| PDF 编辑 | 编辑受支持的页面文本，提取、旋转和裁剪页面，合并 PDF，扁平化 AcroForm 字段，以及移除选定的元数据、动作或注释。 |
| 盖章与签名 | 模拟盖章并可附加自签名 CMS 数字签名，验证 PDF 签名，并在配置后接入外部签章平台。 |
| 表单控件拼装器 `/#/composer` | 从 AcroForm、XFA、页面版式或表格中提取控件，在多页画布上编排，在浏览器中保存可复用控件，并导出可填写的 AcroForm PDF。 |
| Base64 工具 `/#/?tool=base64` | 在浏览器内转换 PDF 与 Base64 或 Data URL，PDF 数据上限为 8 MiB。 |

## 文件处理与存储

- **浏览器端**。工作台已打开的 PDF 字节与未保存的编辑仅保存在当前页面内存中。拼装器的项目文件夹和可复用控件元数据保存在 `IndexedDB`。主题与侧栏宽度等界面偏好保存在 `localStorage`。Base64 转换完全在浏览器内执行。
- **服务端**。请求级 PDF 临时工作区在处理完成时清理。可选的 SHA-256 磁盘缓存会短期保留 PDF 及文件名等最近文件元数据，用于去重和快速重新打开。默认 TTL 为 24 小时，容量上限为 512 MiB。应用配置默认启用缓存。随仓库提供的 Docker Compose 配置默认关闭缓存。可设置 `APP_CACHE_ENABLED=false` 显式关闭。

## 本地开发

前端使用 Vue 3.5、TypeScript 5.9、Vite+ 1.9、Reka UI、Tailwind CSS 4 和随应用打包的 PDF.js 6.5.438。后端使用 Java 25、Spring Boot 4.2.0 和 iText 9.8.1。开发工具链版本锁定在 [mise.toml](mise.toml) 中。

在仓库根目录安装工具链与依赖，并准备 PDF.js 资源。

```sh
mise trust
mise install --locked --jobs 1
mise exec -- pnpm install --frozen-lockfile --strict-peer-dependencies
mise exec -- pnpm prepare:pdfjs
```

在受限网络中，可使用 `PDFJS_ARCHIVE_PATH` 指定本地归档，或使用 `PDFJS_DOWNLOAD_URL` 指定锁定归档的镜像地址。资源脚本会校验归档的 SHA-256。需要调整本地服务配置时，可在同一目录将[配置样例](backend/src/main/resources/application-local.yml.example)复制为 `application-local.yml`。发布打包会排除此文件。

在 Windows 上，从仓库根目录运行 `.\dev.ps1` 可启动前后端。手动启动时，分别在 `backend/` 和仓库根目录打开终端，运行对应命令。

```sh
# 后端（在 backend/ 中运行）
mise exec -- mvnd spring-boot:run

# 前端（在仓库根目录运行）
mise exec -- pnpm dev:frontend
```

打开 `http://127.0.0.1:5173/` 进入工作台。前端将 `/api` 代理到 `http://127.0.0.1:8080`，后端就绪探针为 `/actuator/health/readiness`。

## HTTP API

接口以 `/api/v1` 为前缀。默认上传限制为单个 PDF 25 MiB、150 页。工作台处理单份 PDF 的 POST 接口接收 multipart `file`，开启缓存时也可传入 `cacheKey`。合并接口接收多份 `files`。拼装器解析接口接收上传的 `file` 和可选 `mode`（`AUTO` 或 `TABLE_CELLS`）。导出接口接收 JSON，最多支持 50 页和 500 个控件。

| 操作 | 接口 |
| --- | --- |
| 检查文档、字段与 XFA | `POST /pdf/inspect`、`POST /pdf/xfa` |
| 检查内容流、修订与对象 | `POST /pdf/stream`、`POST /pdf/raw-stream`、`POST /pdf/layers`、`POST /pdf/cos/root`、`POST /pdf/cos/node` |
| 资源审计与预检 | `POST /pdf/resources`、`POST /pdf/preflight` |
| 编辑与转换 | `POST /pdf/edit`、`POST /pdf/xfa/template`、`POST /pdf/text-edit`、`POST /pdf/transform` |
| 页面操作与 PDF 合并 | `POST /pdf/pages/operate`、`POST /pdf/pages/merge` |
| 盖章、签章与验签 | `POST /pdf/mock-stamp`、`POST /pdf/sign`、`POST /pdf/verify` |
| 重新打开已缓存的 PDF | `GET /pdf/recent`、`GET /pdf/cache/{cacheKey}` |
| 解析模板和导出表单 | `POST /composer/parse`、`POST /composer/export` |
| 查询能力开关和在本机 Windows 打开缓存目录 | `GET /system/health`、`POST /system/cache-dir/open` |

请求参数及载荷定义见 [PDF 接口控制器](backend/src/main/java/io/github/aimailabs/zpdf/workbench/PdfController.java)、[拼装器接口控制器](backend/src/main/java/io/github/aimailabs/zpdf/composer/PdfComposerController.java)和[系统接口控制器](backend/src/main/java/io/github/aimailabs/zpdf/system/SystemController.java)。

## 配置

- **存储**。`APP_TEMP_DIR` 和 `APP_CACHE_DIR` 可覆盖 JVM 临时目录下的 `zpdf-work` 与 `zpdf-cache`。`APP_CACHE_TTL`、`APP_CACHE_MAX_TOTAL_BYTES` 和 `APP_CACHE_CLEANUP_CRON` 分别控制缓存保留时间、容量和清理频率。
- **字体**。为 AcroForm 字段回填中文时，通过 `APP_PDF_FONT_PATH` 指定可嵌入的 TTF 或 OTF 字体。拼装器导出可依次回退到 iText 的 `STSong-Light` 和 Helvetica。
- **写入与签章**。`APP_WRITE_ENABLED=false` 可关闭工作台的写入操作。外部签章默认关闭。启用时先配置配对的 `SigningGateway` 与 `SigningVerifier`，再设置 `APP_SIGNING_ENABLED=true` 并将 `APP_SIGNING_PROVIDER` 设为服务商标识。外部签章结果须经结构复检，并由指定验签器返回 `PASSED`，服务端才会返回已签 PDF。非 `prod` 环境可使用 `APP_SIGNING_PROVIDER=mock` 和 `APP_SIGNING_MOCK_OUTCOME` 模拟不同结果以联调。
- **本地验签**。未配置外部验签器时，内置验签器会离线检查密码学完整性与本地信任链。可通过 `APP_SIGNING_TRUST_STORE_PATH` 增加信任库或证书。验签过程不发起外网 OCSP 或 CRL 请求。

## 构建与部署

从仓库根目录运行检查并构建发布 JAR。最后一条命令使用 POSIX shell，生成 JAR 校验和及发布清单。

```sh
mise exec -- pnpm check:frontend
mise exec -- pnpm typecheck:frontend
mise exec -- pnpm test:frontend
mise exec -- pnpm prepare:pdfjs
mise exec -- pnpm build:frontend
cd backend
mise exec -- mvnd -Pdist "-Dzpdf.build.revision=$(git rev-parse HEAD)" clean verify
cd ..
mise exec -- sh deploy/verify-jar.sh backend/target/zpdf-core.jar backend/target/zpdf-core.release.txt > backend/target/zpdf-core.jar.sha256
```

- **单 JAR**。使用 Java 25 运行 `backend/target/zpdf-core.jar`。仓库提供[服务端环境变量样例](deploy/app.env.example)与 [systemd 单元](deploy/zpdf-core.service)。
- **Windows x64**。运行 `mise exec -- powershell -NoProfile -File deploy/package-win.ps1` 可在 `dist/win/` 生成便携 ZIP。默认打包产物启动时会在默认浏览器打开本地界面。参数见[打包脚本](deploy/package-win.ps1)。

### Docker 部署

将 [.env.example](.env.example) 复制为 `.env`。两种方式均需要已有的 `1panel-network`，默认绑定宿主机回环地址的 8080 端口。

- **使用国内镜像自建**。运行 `docker compose up -d --build`。[默认 Compose 文件](docker-compose.yml) 使用 [Dockerfile](Dockerfile) 构建，默认走 Debian、npm 和 Maven 的国内镜像。也可在 `.env` 中配置基础镜像仓库、PDF.js 下载镜像和构建代理。
- **从 GHCR 部署**。在 `.env` 设置 `COMPOSE_FILE=docker-compose.ghcr.yml`，将 `ZPDF_VERSION` 设为已发布的 tag（例如 `v1.2.3`），再运行 `docker compose up -d --pull always`。默认镜像仓库为 `ghcr.io/aimai-labs/z-pdf`。若镜像包为私有，先执行 `docker login ghcr.io`。

推送 Git tag 后，[发布工作流](.github/workflows/release.yml)会将 JAR 和 Windows 便携 ZIP 发布到 GitHub Releases，并用 [Dockerfile.ghcr](Dockerfile.ghcr) 将同一个已验证的 JAR 打包发布到 GHCR。
