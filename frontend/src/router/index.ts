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
