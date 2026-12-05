import { afterEach, describe, expect, it, vi } from "vite-plus/test";
import { errorText, inspectPdfStream, problemText, RequestError } from "./api";

afterEach(() => {
  vi.unstubAllGlobals();
});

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

describe("inspectPdfStream", () => {
  it("uploads the PDF file to /api/v1/pdf/stream and parses the JSON response", async () => {
    const payload = {
      sha256: "abc123",
      pageCount: 1,
      totalEvents: 1,
      eventsTruncated: false,
      pages: [
        {
          pageNumber: 1,
          width: 595,
          height: 842,
          events: [
            {
              index: 0,
              type: "TEXT",
              text: "Party A",
              baseline: { x: 72, y: 700, width: 42, height: 0 },
              rect: [72, 698, 114, 710],
              fontName: "Helvetica",
              fontSize: 12,
            },
          ],
          contentStream: "BT /F1 12 Tf ET",
          contentStreamByteLength: 15,
          contentStreamTruncated: false,
        },
      ],
    };
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      expect(input).toBe("/api/v1/pdf/stream");
      expect(init?.method).toBe("POST");
      const headers = new Headers(init?.headers);
      expect(headers.get("X-Requested-With")).toBe("XMLHttpRequest");
      const body = init?.body;
      expect(body).toBeInstanceOf(FormData);
      const uploaded = body instanceof FormData ? body.get("file") : null;
      expect(uploaded).toBeInstanceOf(File);
      expect((uploaded as File).name).toBe("contract.pdf");
      return new Response(JSON.stringify(payload), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    });
    vi.stubGlobal("fetch", fetchMock);

    const result = await inspectPdfStream(new Uint8Array([37, 80, 68, 70]), "contract.pdf");
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(result).toEqual(payload);
  });
});
