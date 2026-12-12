import { describe, expect, it } from "vite-plus/test";
import { createMemoryHistory } from "vue-router";
import { createAppRouter, routes } from "./index";

describe("router", () => {
  it("注册工作台、控件拼装器与流交互实验室路由并兼容重定向 /tools/base64", async () => {
    expect(routes.map((route) => route.path)).toEqual([
      "/",
      "/composer",
      "/stream-lab",
      "/tools/base64",
    ]);

    const router = createAppRouter(createMemoryHistory());
    await router.push("/tools/base64");
    await router.isReady();
    expect(router.currentRoute.value.name).toBe("workbench");
    expect(router.currentRoute.value.query.tool).toBe("base64");

    await router.push("/stream-lab");
    expect(router.currentRoute.value.name).toBe("stream-lab");
  });
});
