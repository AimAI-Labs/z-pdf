import { describe, expect, it } from "vite-plus/test";
import { createMemoryHistory } from "vue-router";
import { createAppRouter, routes } from "./index";

describe("router", () => {
  it("注册工作台与本地 Base64 路由", async () => {
    const names = routes.map((route) => route.name);
    expect(names).toEqual(["workbench", "base64-tool"]);

    const router = createAppRouter(createMemoryHistory());
    await router.push("/tools/base64");
    await router.isReady();
    expect(router.currentRoute.value.name).toBe("base64-tool");
  });
});
