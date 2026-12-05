# 前端工程规范（frontend/AGENTS.md）

1. **禁止手搓通用能力**：改动页面前先核对已安装组件与目标浏览器标准 Web API。
   - 基础无障碍交互（对话框、焦点管理、键盘导航）使用 **Reka UI**。
   - 样式与动效（AlertDialog、Popover、Tabs、Select、Collapsible 等）采用 **Tailwind CSS v4 + `tw-animate-css` + `class-variance-authority` / `clsx` / `tailwind-merge` + `@lucide/vue`**（shadcn-vue v4 风格薄封装），必须按组件/属性支持 `prefers-reduced-motion`（禁用位移与缩放，避免全局 `0.01ms` 重置）；**PDF 图层、章位坐标与签章确认步骤禁止位移动画**（签章确认弹窗仅允许纯透明度淡入淡出）。
   - PDF 渲染仅使用离线同源的 **Mozilla PDF.js v6.5.438** Display API，不得引入 `pdfjs-dist` 或外部 CDN。
2. **坐标与版本约定**：
   - 屏幕像素不得持久化；使用同一 `page.getViewport` 在 PDF 坐标与 CSS 坐标之间双向换算。
   - 加载 PDF 与字段必须绑定明确的 `documentId + versionId`。
3. **本地 Base64 工具**：
   - 纯浏览器本地转换，禁止上传服务端或写入 `localStorage` / `IndexedDB` / 日志。
4. **类型与校验**：
   - 使用 `vue-tsc` 校验 SFC，使用 Vite+ (`vp`) 统一执行开发、测试、检查与构建。
