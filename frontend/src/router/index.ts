import { createRouter, createWebHashHistory, type RouterHistory } from "vue-router";
import WorkbenchView from "../features/workbench/WorkbenchView.vue";
import Base64ToolView from "../features/base64/Base64ToolView.vue";

export const routes = [
  {
    path: "/",
    name: "workbench",
    component: WorkbenchView,
    meta: { title: "文档工作台" },
  },
  {
    path: "/tools/base64",
    name: "base64-tool",
    component: Base64ToolView,
    meta: { title: "本地 Base64 工具" },
  },
];

export function createAppRouter(history: RouterHistory = createWebHashHistory()) {
  return createRouter({
    history,
    routes,
  });
}
