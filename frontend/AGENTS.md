# 前端工程规范（frontend/AGENTS.md）

1. **禁止手搓通用能力**：改动页面前先核对已安装组件与目标浏览器标准 Web API。
   - 基础无障碍交互（对话框、标签页、焦点管理、键盘导航、树形视图、可调分隔栏）使用 **Reka UI**。
   - 样式与动效使用 **Tailwind CSS 4 + `tw-animate-css`**，必须尊重 `prefers-reduced-motion`；**PDF 图层、章位坐标与签章确认步骤禁止位移动画**（`AlertDialogContent` 与 `SigningPanel` 保持 `fade-only`）。
   - PDF 渲染仅使用离线同源的 **Mozilla PDF.js v6.5.438** Display API（`/vendor/pdfjs/6.5.438/`），不得引入 `pdfjs-dist` 或外部 CDN。
   - 代码预览、Base64 编辑与 XML 格式化复用项目内封装的 `monaco-editor`（`useMonacoEditor` / `CodePreview`）与 `xml-formatter`（Web Worker `xmlFormat.worker.ts`）。
2. **本地内存、浏览器存储与坐标约定**：
   - **工作台（`/`）**：PDF 二进制字节与字段/XFA 绑定草稿仅保存在当前页面内存中，严禁写入 `localStorage` / `IndexedDB` / 日志；传给 PDF.js 时必须传入 `Uint8Array` 副本（`bytes.slice()`，避免 Worker transfer 导致缓冲区 detach），并通过 `enqueuePdfDestroy` 串行销毁加载任务。
   - **表单拼装器（`/composer`）**：仅允许将用户主动保存的项目文件夹与可复用表单控件结构元数据（PDF `pt` 坐标与属性）持久化到浏览器 `IndexedDB`（`zpdf-form-composer`，并提供清空数据库能力），严禁将完整 PDF 二进制或屏幕像素写入 `IndexedDB`。
   - **UI 偏好**：`localStorage` 仅用于轻量界面偏好（主题模式 `zpdf.theme`、工作台侧栏宽度 `zpdf.workbench.sidebarWidth`、文本预览抽屉宽度 `reka:zpdf.workbench.codePreviewWidth`、Base64 抽屉宽度 `reka:zpdf.workbench.base64DrawerWidth`），不得存储业务数据或文档坐标。
   - 屏幕像素不得持久化；使用同一 `page.getViewport` 在 PDF 坐标与 CSS 坐标之间双向换算。
   - 预览、字段编辑、XFA/数据流检查与签章面板必须绑定明确的本地快照键（`snapshotKey`），防止异步切换竞态。
3. **本地 Base64 抽屉**：
   - 路由 `/tools/base64` 重定向至 `/?tool=base64` 打开 `Base64Drawer`，纯浏览器本地转换（上限 8 MiB）。转换使用的 PDF 字节、文件名与 Base64 内容禁止上传服务端或写入 `localStorage` / `IndexedDB` / 日志。
4. **类型与校验**：
   - 使用 `vue-tsc` 校验 SFC（`pnpm -C frontend typecheck`），使用 Vite+ (`vp`) 统一执行开发、测试、检查与构建（`pnpm -C frontend check`、`test`、`build`）。
