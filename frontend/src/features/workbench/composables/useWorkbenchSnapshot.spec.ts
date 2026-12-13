import { ref } from "vue";
import { expect, it, vi } from "vite-plus/test";
import { fetchRecentPdfs, type RecentPdf } from "../api";
import { useWorkbenchSnapshot } from "./useWorkbenchSnapshot";

vi.mock("vue", async (original) => ({
  ...(await original<typeof import("vue")>()),
  onBeforeUnmount: vi.fn(),
}));
vi.mock("@/components/ui/toast", () => ({ toast: { success: vi.fn(), error: vi.fn() } }));
vi.mock("../api", () => ({
  fetchRecentPdfs: vi.fn(),
  deleteCachedPdf: vi.fn().mockResolvedValue({ deleted: true }),
  clearCachedPdfs: vi.fn().mockResolvedValue({ deleted: 1, skipped: 0 }),
}));

function workbench() {
  return useWorkbenchSnapshot({
    page: ref(1),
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
