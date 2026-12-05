# 项目协作与工程约束（AGENTS.md）

本仓库为**PDF 报表工作台**单仓库工程，遵循 `docs/00-开发总纲.md` 与 `docs/技术基线-v0.12.md`。

## 固定基线
- **单仓库、单 JAR、复用现有 PG18**：不引入 Redis、消息队列、对象存储或独立前端容器。
- **前端**：Vue 3.5.47、TypeScript 5.9.3、Vue Router 4.x（Hash 模式）、Vite+ 1.9.0、Reka UI 2.12.0、Tailwind CSS 4.3.5（`@tailwindcss/vite`）+ `tw-animate-css` 1.4.0 + `class-variance-authority` / `clsx` / `tailwind-merge` + `@lucide/vue`（shadcn-vue v4 风格）、Mozilla PDF.js v6.5.438 官方 Release（离线同源加载，不装 `pdfjs-dist`，不走 CDN）。
- **后端**：Temurin JDK 25、Spring Boot 4.2.0、mvnd 1.0.6（内嵌 Maven 3.9.16，由 mise 固定）、Flyway、pgJDBC 显式锁定 `42.7.15`、iText Core Java 9.8.1（`kernel` + `forms`）。

## 红线约束
- 禁止在仓库中提交真实业务 PDF 样本、真实凭据或 `app.env`。
- 禁止在数据库事务内调用外部签章平台；严禁将平台成功等同于验签通过。
- 审计日志不得记录 PDF 原文、字段值、Base64 或凭据。
- 前端修改须遵循 `frontend/AGENTS.md`。

## Git 提交规范
- 每完成一项需求，必须创建原子化 Git 提交。每个提交只包含同一项需求的相关变更，暂存时按文件或变更片段选择范围。
- 提交信息遵循 Conventional Commits，格式为 `<type>(<scope>): <summary>`（`scope` 可省略）。标题、正文和页脚全部使用英文。
- 默认忽略仓库根目录 `/docs/` 下的文档变更，即使变更与当前需求相关。只有用户明确要求纳入提交时，才暂存并提交其指定的文档。
