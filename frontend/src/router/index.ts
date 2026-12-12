import {
  createRouter,
  createWebHashHistory,
  type RouteRecordRaw,
  type RouterHistory,
} from "vue-router";
import WorkbenchView from "../features/workbench/WorkbenchView.vue";

export const routes: RouteRecordRaw[] = [
  {
    path: "/",
    name: "workbench",
    component: WorkbenchView,
    meta: { title: "文档工作台" },
  },
  {
    path: "/composer",
    name: "composer",
    component: () => import("../features/composer/FormComposerView.vue"),
    meta: { title: "表单控件拼装器" },
  },
  {
    path: "/stream-lab",
    name: "stream-lab",
    component: () => import("../features/stream-lab/StreamLabView.vue"),
    meta: { title: "PDF 流交互实验室" },
  },
  {
    path: "/tools/base64",
    redirect: { name: "workbench", query: { tool: "base64" } },
  },
];

export function createAppRouter(history: RouterHistory = createWebHashHistory()) {
  return createRouter({
    history,
    routes,
  });
}
