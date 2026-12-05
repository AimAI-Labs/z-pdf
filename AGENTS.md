# 项目协作与工程约束（AGENTS.md）

本仓库为 **PDF 无状态处理工作台**单仓库工程，遵循 `docs/00-开发总纲.md`。

## 固定基线
- **单仓库、单 JAR、无数据库、无服务端文件持久化**：不引入 PostgreSQL、Flyway、Redis、消息队列、对象存储或独立前端容器；PDF 文件仅在请求级临时目录中流式处理并在请求结束时立即删除。
- **前端**：Vue 3.5.47、TypeScript 5.9.3、Vue Router 4.x（Hash 模式）、Vite+ 1.9.0、Reka UI 2.12.0、Tailwind CSS 4.3.5（`@tailwindcss/vite`）+ `tw-animate-css` 1.4.0 + `class-variance-authority` / `clsx` / `tailwind-merge` + `@lucide/vue`（shadcn-vue v4 风格）、Mozilla PDF.js v6.5.438 官方 Release（离线同源加载，不装 `pdfjs-dist`，不走 CDN）。
- **后端**：Temurin JDK 25、Spring Boot 4.2.0、mvnd 1.0.6（内嵌 Maven 3.9.16，由 mise 固定）、iText Core Java 9.8.1（`kernel` + `forms` + `font-asian`）。

## 红线约束
- 禁止在仓库中提交真实业务 PDF 样本、真实凭据或 `app.env`。
- 禁止将用户上传或处理后的 PDF 持久化到数据库或服务端持久目录；请求结束后必须清理临时文件。
- 严禁将外部签章平台返回成功等同于验签通过；必须经结构复检与指定 `SigningVerifier` 验签 `PASSED` 后才返回已签 PDF。
- 操作日志不得记录 PDF 原文、原始文件名、字段值、Base64 或凭据。
- 前端修改须遵循 `frontend/AGENTS.md`。

## 开发方式
- 直接编码需求，无需 TDD 驱动及测试。

## Git 提交规范
- 每完成一项需求，必须创建原子化 Git 提交。每个提交只包含同一项需求的相关变更，暂存时按文件或变更片段选择范围。
- 提交信息遵循 Conventional Commits，格式为 `<type>(<scope>): <summary>`（`scope` 可省略）。标题、正文和页脚全部使用英文。
- 默认忽略仓库根目录 `/docs/` 下的文档变更，即使变更与当前需求相关。只有用户明确要求纳入提交时，才暂存并提交其指定的文档。
