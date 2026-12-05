import { describe, expect, it } from "vite-plus/test";
import { createMemoryHistory } from "vue-router";
import { createAppRouter, routes } from "./index";

describe("router", () => {
  it("注册工作台与控件拼装器路由并兼容重定向 /tools/base64", async () => {
    expect(routes.map((route) => route.path)).toEqual(["/", "/composer", "/tools/base64"]);

    const router = createAppRouter(createMemoryHistory());
    await router.push("/tools/base64");
    await router.isReady();
    expect(router.currentRoute.value.name).toBe("workbench");
    expect(router.currentRoute.value.query.tool).toBe("base64");
  });
});
