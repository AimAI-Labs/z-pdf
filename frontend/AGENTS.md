# 前端工程规范（frontend/AGENTS.md）

1. **禁止手搓通用能力**：改动页面前先核对已安装组件与目标浏览器标准 Web API。
   - 基础无障碍交互（对话框、焦点管理、键盘导航）使用 **Reka UI**。
   - 动效（Popover、Tabs 等）使用 **`@animate-ui/vue` + `motion-v`**，必须支持 `prefers-reduced-motion`；**PDF 图层、章位坐标与签章确认步骤禁止位移动画**。
   - PDF 渲染仅使用离线同源的 **Mozilla PDF.js v6.5.438** Display API，不得引入 `pdfjs-dist` 或外部 CDN。
2. **坐标与版本约定**：
   - 屏幕像素不得持久化；使用同一 `page.getViewport` 在 PDF 坐标与 CSS 坐标之间双向换算。
   - 加载 PDF 与字段必须绑定明确的 `documentId + versionId`。
3. **本地 Base64 工具**：
   - 纯浏览器本地转换，禁止上传服务端或写入 `localStorage` / `IndexedDB` / 日志。
4. **类型与校验**：
   - 使用 `vue-tsc` 校验 SFC，使用 Vite+ (`vp`) 统一执行开发、测试、检查与构建。
