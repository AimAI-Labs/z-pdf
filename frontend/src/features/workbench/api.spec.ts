import { describe, expect, it } from "vite-plus/test";
import { errorText, problemText, RequestError } from "./api";

describe("workbench api error mapping", () => {
  it("maps stateless pdf and signing error codes to Chinese descriptions", () => {
    expect(problemText("PDF_INVALID")).toContain("损坏");
    expect(problemText("SIGN_VERIFICATION_FAILED")).toContain("验签");
    expect(problemText("SIGNING_DISABLED")).toContain("未开放签章");
  });

  it("includes trace id in formatted error messages", () => {
    const error = new RequestError(502, {
      code: "SIGN_RESULT_INVALID",
      traceId: "trace-123",
    });
    expect(errorText(error)).toContain("trace-123");
    expect(errorText(error)).toContain("校验未通过");
  });
});
