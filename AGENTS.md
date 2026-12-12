# 项目协作与工程约束（AGENTS.md）

本仓库为 **PDF 无状态处理工作台**单仓库工程，遵循 `docs/00-开发总纲.md`。

## 固定基线
- **单仓库、单 JAR、无数据库、无服务端业务持久化**：不引入 PostgreSQL、Flyway、Redis、消息队列、对象存储或独立前端容器；PDF 文件仅在请求级临时目录（`PdfTempWorkspace`）中流式处理并在请求结束时立即删除，另支持可选配置短期 TTL 本地磁盘 SHA-256 缓存（`PdfCacheStore`，按内容摘要去重并自动过期淘汰，不作为业务存储）。
- **前端**：Vue 3.5.47、TypeScript 5.9.3、Vue Router 4.6.5（Hash 模式）、Vite+ 1.9.0、Reka UI 2.12.0、Tailwind CSS 4.3.5（`@tailwindcss/vite`）+ `tw-animate-css` 1.4.0 + `class-variance-authority` / `clsx` / `tailwind-merge` + `@lucide/vue` 1.87.0（shadcn-vue v4 风格）、`monaco-editor` 0.58.0、`xml-formatter` 3.7.0、Mozilla PDF.js v6.5.438 官方 Release（离线同源加载，不装 `pdfjs-dist`，不走 CDN）。
- **后端**：Temurin JDK 25、Spring Boot 4.2.0、mvnd 1.0.6（内嵌 Maven 3.9.16，由 mise 固定）、iText Core Java 9.8.1（`kernel` + `forms` + `font-asian` + `sign` + `bouncy-castle-adapter`）。

## 红线约束
- 禁止在仓库中提交真实业务 PDF 样本、真实凭据或 `app.env`。
- 禁止将用户上传或处理后的 PDF 持久化到数据库或服务端业务目录；请求级临时文件必须在请求结束后立即清理，服务端磁盘仅允许受 TTL 与容量上限约束的 `PdfCacheStore` 临时去重缓存。
- 严禁将外部签章平台返回成功等同于验签通过；必须经结构复检与指定 `SigningVerifier` 验签 `PASSED` 后才返回已签 PDF。
- 操作日志不得记录 PDF 原文、原始文件名、字段值、Base64 或凭据。
- 前端修改须遵循 `frontend/AGENTS.md`（工作台 PDF 字节仅存当前页面内存，浏览器 `IndexedDB` 仅用于 `/composer` 表单控件拼装器元数据）。

## 开发方式
- 直接编码需求，无需 TDD 驱动及测试。

## Git 提交规范
- 每完成一项需求，必须创建原子化 Git 提交。每个提交只包含同一项需求的相关变更，暂存时按文件或变更片段选择范围。
- 提交信息遵循 Conventional Commits，格式为 `<type>(<scope>): <summary>`（`scope` 可省略）。标题、正文和页脚全部使用英文。
- 默认忽略仓库根目录 `/docs/` 下的文档变更，即使变更与当前需求相关。只有用户明确要求纳入提交时，才暂存并提交其指定的文档。

## Git 标签版本规范
- 采用 [SemVer 2.0.0](https://semver.org/)。正式版本号为 `X.Y.Z`，对应的 Git 标签为 `vX.Y.Z`。
- 以上一个正式发布版本为基准，按本次发布中最高的变更级别递增一次。兼容性以项目文档公开承诺的接口和行为为准。
- 公开 API 有不向后兼容的变更时，主版本号 `X` 加 1，`Y` 和 `Z` 归零。
- 向后兼容地新增功能或标记公开 API 为弃用时，次版本号 `Y` 加 1，`Z` 归零。重大且向后兼容的内部改进也可升次版本。
- 仅包含向后兼容的问题修复时，修订号 `Z` 加 1。
- 已发布的标签固定指向原提交，后续修正通过新版本发布。
