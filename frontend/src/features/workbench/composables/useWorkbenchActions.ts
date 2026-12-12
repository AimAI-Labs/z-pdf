import { ref, shallowRef, type Ref } from "vue";
import { toast } from "@/components/ui/toast";
import { triggerPdfDownload } from "@/lib/download";
import {
  errorText,
  mockStampPdf,
  signPdf,
  type BinaryPdfResult,
  type SigningRequest,
} from "../api";
import { VERIFICATION_LABELS } from "../signing/verificationLabels";
import type {
  PdfSnapshot,
  ResetEditingOptions,
  useWorkbenchSnapshot,
} from "./useWorkbenchSnapshot";

const stampModeLabel: Record<string, string> = {
  UNSIGNED_FIELD: "已有未签名域",
  KEYWORD: "关键字定位",
  PLACEMENT: "指定坐标",
  DEFAULT_FALLBACK: "未命中关键字，已回退末页默认位置",
  DEFAULT_LAST_PAGE: "末页默认位置",
};

type Workflow = Pick<
  ReturnType<typeof useWorkbenchSnapshot>,
  "busy" | "inspecting" | "writeSnapshot" | "commitBinaryResult"
>;

export function useWorkbenchActions(session: Workflow, signal: AbortSignal, page: Ref<number>) {
  const pendingKind = ref<SigningRequest["kind"]>();
  const recovery = shallowRef<BinaryPdfResult>();
  let sequence = 0;

  function downloadRecovery() {
    const file = recovery.value;
    if (!file) return;
    triggerPdfDownload(file.bytes, file.filename);
    recovery.value = undefined;
  }

  async function runWrite<T extends BinaryPdfResult>(
    snapshot: PdfSnapshot,
    kind: "EDITED" | SigningRequest["kind"],
    send: () => Promise<T>,
    success: (result: T, updated: PdfSnapshot) => void,
    onError?: (failure: unknown) => void,
    resetOptions?: ResetEditingOptions,
  ) {
    if (
      signal.aborted ||
      session.busy.value ||
      session.inspecting.value ||
      session.writeSnapshot.value?.key !== snapshot.key
    )
      return;
    const operation = ++sequence;
    const isCurrent = () =>
      !signal.aborted &&
      operation === sequence &&
      session.writeSnapshot.value?.key === snapshot.key;
    session.busy.value = true;
    pendingKind.value = kind === "EDITED" ? undefined : kind;
    let result: T | undefined;
    try {
      result = await send();
      if (!isCurrent()) return;
      const updated = await session.commitBinaryResult(result, kind, isCurrent, resetOptions);
      if (updated) success(result, updated);
    } catch (failure) {
      if (!isCurrent()) return;
      if (result && kind !== "EDITED") recovery.value = result;
      toast.error(errorText(failure));
      onError?.(failure);
    } finally {
      if (operation === sequence) {
        pendingKind.value = undefined;
        session.busy.value = false;
      }
    }
  }

  async function submitSigning(request: SigningRequest) {
    const snapshot = session.writeSnapshot.value;
    if (!snapshot?.inspected || snapshot.key !== request.snapshotKey) return;
    if (recovery.value) {
      toast.warning("请先下载或放弃上次返回的结果，避免重复签章。");
      return;
    }
    const { bytes, filename, cacheKey } = snapshot;
    if (request.kind === "SIGNED") {
      return runWrite(
        snapshot,
        request.kind,
        () => signPdf(bytes, filename, request.placement, signal, cacheKey),
        (result, updated) => {
          const hitSuffix = result.cacheHit || updated.cacheHit ? "（已读取服务端缓存）" : "";
          toast.success(`签章与验签已通过，已加载已签 PDF，可直接下载保存${hitSuffix}。`);
        },
      );
    }
    return runWrite(
      snapshot,
      request.kind,
      () => mockStampPdf(bytes, filename, request.options, request.image, signal, cacheKey),
      (result, updated) => {
        if (!updated.inspected) return;
        if (result.stampPage && result.stampPage <= updated.inspected.pageCount) {
          page.value = result.stampPage;
        }
        const modeDesc = (result.stampMode && stampModeLabel[result.stampMode]) || "默认定位";
        const scopeDesc = result.allPages
          ? `全 ${updated.inspected.pageCount} 页`
          : result.stampPage
            ? `第 ${result.stampPage} 页`
            : "目标页";
        const sigDesc = result.signatureAdded ? "已新增模拟数字签名" : "仅盖视觉章，未新增数字签名";
        const verification = result.signatureState
          ? VERIFICATION_LABELS[result.signatureState]
          : undefined;
        const status = verification ? ` · 结果文件${verification.text}` : "";
        const hitSuffix = result.cacheHit || updated.cacheHit ? " · 已读取服务端缓存" : "";
        const message = `模拟盖章完成（${modeDesc} · ${scopeDesc} · ${sigDesc}${status}${hitSuffix}）。`;
        if (verification?.tone === "warn") toast.warning(message);
        else toast.success(message);
      },
    );
  }

  return { pendingKind, recovery, downloadRecovery, submitSigning, runWrite };
}
