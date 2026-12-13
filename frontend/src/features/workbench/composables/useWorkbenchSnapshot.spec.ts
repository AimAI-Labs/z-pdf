import { ref } from "vue";
import { expect, it, vi } from "vite-plus/test";
import { fetchRecentPdfs, inspectPdf, type RecentPdf } from "../api";
import { useWorkbenchSnapshot } from "./useWorkbenchSnapshot";

vi.mock("vue", async (original) => ({
  ...(await original<typeof import("vue")>()),
  onBeforeUnmount: vi.fn(),
}));
vi.mock("@/components/ui/toast", () => ({ toast: { success: vi.fn(), error: vi.fn() } }));
vi.mock("../api", () => ({
  fetchRecentPdfs: vi.fn(),
  inspectPdf: vi.fn(),
  deleteCachedPdf: vi.fn().mockResolvedValue({ deleted: true }),
  clearCachedPdfs: vi.fn().mockResolvedValue({ deleted: 1, skipped: 0 }),
}));

function workbench(cacheEnabled = true) {
  return useWorkbenchSnapshot({
    page: ref(1),
    cacheEnabled: ref(cacheEnabled),
    tab: ref("fields"),
    layersPanelActive: ref(false),
    lifetimeSignal: new AbortController().signal,
    onResetEditingState: vi.fn(),
    onCloseBase64: vi.fn(),
    askDiscard: vi.fn(),
  });
}

const entry: RecentPdf = {
  sha256: "first",
  name: "one.pdf",
  pageCount: 1,
  byteLength: 1024,
  format: "PLAIN",
  parsedAt: "2026-01-01T00:00:00Z",
};

it.each(["delete", "clear", "refresh"])(
  "ignores a list response arriving after %s",
  async (action) => {
    const session = workbench();
    vi.mocked(fetchRecentPdfs).mockResolvedValueOnce([entry]);
    await session.loadRecentPdfs();
    expect(session.recentPdfs.value).toEqual([entry]);

    let finish!: () => void;
    const pending = new Promise<RecentPdf[]>((resolve) => {
      finish = () => resolve([entry]);
    });
    vi.mocked(fetchRecentPdfs).mockReturnValueOnce(pending);
    const stale = session.loadRecentPdfs();
    if (action === "delete") await session.deleteRecentPdf(entry.sha256);
    if (action === "clear") await session.clearRecentPdfs();
    if (action === "refresh") {
      vi.mocked(fetchRecentPdfs).mockResolvedValueOnce([]);
      await session.loadRecentPdfs();
    }
    finish();
    await stale;
    expect(session.recentPdfs.value).toEqual([]);
  },
);

it("evicts the oldest offline PDF when recent snapshots exceed 50 MiB", async () => {
  const session = workbench(false);
  const file = new File([new Uint8Array(17 * 1024 * 1024)], "offline.pdf");
  for (const sha256 of ["one", "two", "three"]) {
    vi.mocked(inspectPdf).mockResolvedValueOnce({
      sha256,
      name: file.name,
      byteLength: file.size,
      pageCount: 1,
      format: "PLAIN",
      cached: false,
      hasSignature: false,
      editable: false,
      reason: null,
      fields: [],
      signatures: [],
      warnings: [],
      capabilities: { canEdit: false, canSign: false, canPlaceSignature: false, canVerify: true },
    });
    await session.openLocalFile(file);
  }
  expect(session.recentPdfs.value.map((item) => item.sha256)).toEqual(["three", "two"]);
  await session.clearRecentPdfs();
});
