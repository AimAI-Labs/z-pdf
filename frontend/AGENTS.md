# 前端工程规范（frontend/AGENTS.md）

1. **禁止手搓通用能力**：改动页面前先核对已安装组件与目标浏览器标准 Web API。
   - 基础无障碍交互（对话框、标签页、焦点管理、键盘导航）使用 **Reka UI**。
   - 样式与动效使用 **Tailwind CSS 4 + `tw-animate-css`**，必须尊重 `prefers-reduced-motion`；**PDF 图层、章位坐标与签章确认步骤禁止位移动画**。
   - PDF 渲染仅使用离线同源的 **Mozilla PDF.js v6.5.438** Display API，不得引入 `pdfjs-dist` 或外部 CDN。
2. **本地内存与坐标约定**：
   - PDF 仅保存在当前页面内存中，不得写入 `localStorage` / `IndexedDB` / 日志；传给 PDF.js 时必须传入 `Uint8Array` 副本（避免 Worker transfer 导致缓冲区 detach）。
   - 屏幕像素不得持久化；使用同一 `page.getViewport` 在 PDF 坐标与 CSS 坐标之间双向换算。
   - 预览、字段编辑与签章面板必须绑定明确的本地快照键（`snapshotKey`），防止异步切换竞态。
3. **本地 Base64 工具**：
   - 纯浏览器本地转换，禁止上传服务端或写入 `localStorage` / `IndexedDB` / 日志。
4. **类型与校验**：
   - 使用 `vue-tsc` 校验 SFC，使用 Vite+ (`vp`) 统一执行开发、测试、检查与构建。
