import type { VerificationState } from "../api";

export const VERIFICATION_LABELS: Record<
  VerificationState,
  { text: string; tone?: "ok" | "warn" }
> = {
  UNSIGNED: { text: "未检测到数字签名" },
  SIGNATURE_DETECTED: { text: "检测到签名标记", tone: "warn" },
  INTEGRITY_ONLY: { text: "签名完整（证书未受信任）", tone: "warn" },
  VERIFIED: { text: "验签通过", tone: "ok" },
  REJECTED: { text: "验签未通过", tone: "warn" },
  VERIFIER_UNAVAILABLE: { text: "验签服务暂不可用", tone: "warn" },
};
