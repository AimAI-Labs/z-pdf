# ZPDF 工作台（zpdf-core）

单仓库、单 JAR、复用现有 PostgreSQL 18 的 PDF 报表工作台脚手架工程，遵循 [docs/00-开发总纲.md](docs/00-开发总纲.md) 与 [docs/技术基线-v0.12.md](docs/技术基线-v0.12.md)。

## 目录结构

```text
z-pdf/
├── mise.toml                 # 固定 Node 24.18.1 / pnpm 12.26.0 / Temurin JDK 25.0.5.1 / mvnd 1.0.6
├── package.json              # 根工作区脚本
├── pnpm-workspace.yaml       # pnpm monorepo 与 Vite+ catalog
├── frontend/                 # Vue 3.5.47 + TS 5.9.3 + Vite+ 1.9.0 + Reka UI + Animate UI
│   ├── vendor/pdfjs.release.json
│   └── scripts/fetch-pdfjs.mjs
├── backend/                  # Spring Boot 4.2.0 + Java 25 + mvnd 1.0.6 + iText 9.8.1 + pgJDBC 42.7.15
├── fixtures/pdfs/            # 脱敏或合成样本占位（禁止提交真实业务 PDF）
├── deploy/                   # 外置环境变量样例与 systemd unit
└── docs/                     # 开发交付手册与技术基线
```

## 本地开发

```powershell
# 1. 初始化工具链（联网环境）
mise trust
mise install

# 2. 安装前端依赖并准备离线 PDF.js v6.5.438（可设 PDFJS_ARCHIVE_PATH / PDFJS_DOWNLOAD_URL 走私有制品库）
pnpm install --frozen-lockfile --strict-peer-dependencies
pnpm prepare:pdfjs

# 3. 启动后端（注入隔离 PG18 测试库环境变量）
cd backend
mvnd spring-boot:run

# 4. 另开终端启动前端（/api 自动代理至 http://127.0.0.1:8080）
pnpm dev:frontend
```

## 单 JAR 发布构建

```powershell
pnpm prepare:pdfjs
pnpm build:frontend
cd backend
mvnd -Pdist clean verify
# 产物位于 backend/target/zpdf-core.jar（内含 BOOT-INF/classes/static/ 与离线 PDF.js 6.5.438）
```
