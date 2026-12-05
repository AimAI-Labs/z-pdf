<script setup lang="ts">
import { ShieldCheck, Stamp } from "@lucide/vue";
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogTitle,
  AlertDialogTrigger,
} from "@/components/ui/alert-dialog";
import { Button } from "@/components/ui/button";
import { toast } from "@/components/ui/toast";
import {
  errorText,
  signPdf,
  verifyPdf,
  type BinaryPdfResult,
  type CertificateStatus,
  type InspectResult,
  type SignaturePlacement,
  type VerificationMode,
  type VerificationState,
  type VerifyResult,
} from "./api";
import { formatSignatureRegion } from "./signatureRegion";

const props = defineProps<{
  snapshotKey: string;
  bytes: Uint8Array;
  filename: string;
  inspected: InspectResult;
  signedByWorkbench: boolean;
  enabled: boolean;
  blocked: boolean;
  unsaved: boolean;
  placement?: SignaturePlacement;
}>();

const emit = defineEmits<{
  submitting: [boolean];
  signed: [BinaryPdfResult];
}>();

const signing = ref(false);
const verifying = ref(false);
const verification = shallowRef<VerifyResult>();
const lifetime = new AbortController();

const signatureRegions = computed(() => {
  const regions = new Map<string, InspectResult["fields"][number]["widgets"]>();
  for (const field of props.inspected.fields) {
    if (field.kind !== "SIGNATURE") continue;
    const widgets = field.widgets.filter(({ rect: [left = 0, bottom = 0, right = 0, top = 0] }) => {
      return right > left && top > bottom;
    });
    if (widgets.length) regions.set(field.fullName, widgets);
  }
  return regions;
});

const canSubmit = computed(
  () =>
    !props.blocked &&
    !props.unsaved &&
    !signing.value &&
    !verifying.value &&
    props.enabled &&
    props.inspected.capabilities.canSign,
);

const verificationLabel: Record<VerificationState, { text: string; tone?: "ok" | "warn" }> = {
  UNSIGNED: { text: "未检测到数字签名" },
  SIGNATURE_DETECTED: { text: "检测到签名标记", tone: "warn" },
  INTEGRITY_ONLY: { text: "签名完整（证书未受信任）", tone: "warn" },
  VERIFIED: { text: "验签通过", tone: "ok" },
  REJECTED: { text: "验签未通过", tone: "warn" },
  VERIFIER_UNAVAILABLE: { text: "验签服务暂不可用", tone: "warn" },
};

const modeLabel: Record<VerificationMode, string | null> = {
  NONE: null,
  LOCAL: "本地密码学验签",
  EXTERNAL: "外部验签服务",
};

const certStatusLabel: Record<CertificateStatus, { text: string; tone: "ok" | "warn" }> = {
  TRUSTED: { text: "证书受信任", tone: "ok" },
  UNTRUSTED: { text: "证书未受信任", tone: "warn" },
  EXPIRED: { text: "证书已过期", tone: "warn" },
  INVALID: { text: "证书无效", tone: "warn" },
};

const failureReasonLabel: Record<string, string> = {
  INTEGRITY_FAILED: "摘要或签名值校验失败，文档可能已被篡改。",
  INVALID_SIGNATURE_DATA: "签名数据格式无效或无法解析。",
  DOCUMENT_MODIFIED_AFTER_SIGN: "签名后文档存在未受保护的增量修改。",
};

function formatDateTime(value: string | null) {
  if (!value) return null;
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString();
}

watch(
  () => props.snapshotKey,
  () => {
    verification.value = undefined;
  },
);

async function executeSign() {
  if (!canSubmit.value) return;
  signing.value = true;
  emit("submitting", true);
  try {
    const result = await signPdf(props.bytes, props.filename, props.placement, lifetime.signal);
    if (!lifetime.signal.aborted) {
      emit("signed", result);
    }
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      toast.error(errorText(failure));
    }
  } finally {
    signing.value = false;
    emit("submitting", false);
  }
}

async function runVerify() {
  if (props.blocked || signing.value || verifying.value) return;
  const snapshotKey = props.snapshotKey;
  verifying.value = true;
  try {
    const result = await verifyPdf(props.bytes, props.filename, lifetime.signal);
    if (!lifetime.signal.aborted && props.snapshotKey === snapshotKey) {
      verification.value = result;
      const summary = verificationLabel[result.state];
      if (summary.tone === "ok") toast.success(summary.text);
      else if (summary.tone === "warn") toast.warning(summary.text);
      else toast.info(summary.text);
    }
  } catch (failure) {
    if (!lifetime.signal.aborted && props.snapshotKey === snapshotKey) {
      toast.error(errorText(failure));
    }
  } finally {
    verifying.value = false;
  }
}

onBeforeUnmount(() => {
  lifetime.abort();
  if (signing.value) emit("submitting", false);
});
</script>

<template>
  <section class="grid gap-3.5" aria-label="签章与验签">
    <p
      v-if="signedByWorkbench"
      class="rounded-md border border-emerald-600/20 bg-emerald-50/80 px-3.5 py-2.5 text-[13px] leading-relaxed text-emerald-900 dark:border-emerald-400/30 dark:bg-emerald-500/12 dark:text-emerald-200"
    >
      当前 PDF 已在本次会话通过同步签章与验签门禁。
    </p>
    <p
      v-else-if="inspected.hasSignature"
      class="rounded-md border border-amber-600/25 bg-amber-50/80 px-3.5 py-2.5 text-[13px] leading-relaxed text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-200"
    >
      当前 PDF 包含数字签名，字段已锁定为只读。
    </p>
    <p v-else class="text-[13px] text-muted-foreground">当前 PDF 未检测到数字签名。</p>

    <div class="flex flex-wrap items-center gap-2">
      <AlertDialog v-if="canSubmit">
        <AlertDialogTrigger as-child>
          <Button type="button" variant="default" size="sm" :disabled="signing || verifying">
            <Stamp class="size-3.5" />
            执行签章
          </Button>
        </AlertDialogTrigger>
        <!-- 签章确认步骤遵循红线：禁止位移动画，仅纯透明度淡入淡出 -->
        <AlertDialogContent fade-only>
          <div class="space-y-2">
            <AlertDialogTitle class="text-[17px] font-semibold tracking-[-0.018em] text-foreground">
              确认对当前 PDF 执行签章？
            </AlertDialogTitle>
            <AlertDialogDescription
              class="text-[14px] leading-relaxed tracking-[-0.01em] text-muted-foreground"
            >
              {{
                placement ? `章位在第 ${placement.pageIndex + 1} 页。` : "使用平台默认章位。"
              }}后端将在验签通过后返回已签 PDF，服务端不会留存该文件。
            </AlertDialogDescription>
          </div>
          <div class="flex justify-end gap-2.5">
            <AlertDialogCancel as-child>
              <Button type="button" variant="outline" size="sm">取消</Button>
            </AlertDialogCancel>
            <AlertDialogAction as-child>
              <Button type="button" variant="default" size="sm" @click="executeSign">
                确认签章
              </Button>
            </AlertDialogAction>
          </div>
        </AlertDialogContent>
      </AlertDialog>

      <Button
        type="button"
        variant="outline"
        size="sm"
        :disabled="blocked || signing || verifying"
        @click="runVerify"
      >
        <ShieldCheck class="size-3.5" />
        {{ verifying ? "正在检查签名…" : "检查签名 / 验签" }}
      </Button>
    </div>

    <p v-if="unsaved" class="text-[12px] text-muted-foreground">
      请先应用或放弃当前字段修改，再执行签章。
    </p>
    <p v-else-if="!enabled && !inspected.hasSignature" class="text-[12px] text-muted-foreground">
      当前环境未开放签章提交。
    </p>
    <p
      v-else-if="!inspected.capabilities.canSign && !inspected.hasSignature"
      class="text-[12px] text-muted-foreground"
    >
      当前 PDF 格式不支持签章。
    </p>
    <p v-if="signing" class="text-[12px] text-muted-foreground" role="status">
      正在调用签章与验签服务…
    </p>

    <Transition name="fade-soft">
      <div
        v-if="verification"
        class="grid gap-3 rounded-md border border-foreground/[0.08] bg-background p-3.5"
        aria-live="polite"
      >
        <div class="flex flex-wrap items-center gap-2">
          <StatusBadge :tone="verificationLabel[verification.state].tone">
            {{ verificationLabel[verification.state].text }}
          </StatusBadge>
          <span
            v-if="modeLabel[verification.mode]"
            class="text-[11px] font-normal text-muted-foreground"
          >
            {{ modeLabel[verification.mode] }}
          </span>
        </div>

        <p
          v-if="verification.state === 'INTEGRITY_ONLY'"
          class="text-[12px] leading-relaxed text-amber-900 dark:text-amber-200"
        >
          文档内容未被篡改，但签章证书不在当前信任库中或已超出有效期。
        </p>

        <ul v-if="verification.signatures.length > 0" class="grid gap-2">
          <li
            v-for="(sig, index) in verification.signatures"
            :key="`${sig.fieldName}-${index}`"
            class="grid gap-1.5 rounded-sm border border-foreground/[0.07] bg-card p-3 text-[12px]"
          >
            <div class="flex flex-wrap items-center justify-between gap-1.5">
              <span class="font-semibold text-foreground break-all">
                {{ sig.signerName || sig.fieldName }}
              </span>
              <StatusBadge :tone="certStatusLabel[sig.certificateStatus].tone">
                {{ certStatusLabel[sig.certificateStatus].text }}
              </StatusBadge>
            </div>

            <div class="flex flex-wrap gap-x-3 gap-y-0.5 text-[11px] text-muted-foreground">
              <span
                :class="
                  sig.integrityValid
                    ? 'text-emerald-700 dark:text-emerald-300'
                    : 'font-semibold text-amber-800 dark:text-amber-300'
                "
              >
                {{ sig.integrityValid ? "完整性校验通过" : "完整性校验未通过" }}
              </span>
              <span>
                {{
                  sig.coversWholeDocument
                    ? "覆盖全文档"
                    : `修订 ${sig.revision}/${sig.totalRevisions}（未覆盖至末尾）`
                }}
              </span>
              <span v-if="sig.digestAlgorithm">
                {{
                  sig.encryptionAlgorithm
                    ? `${sig.digestAlgorithm} / ${sig.encryptionAlgorithm}`
                    : sig.digestAlgorithm
                }}
              </span>
            </div>

            <dl class="grid gap-0.5 text-[11px] text-muted-foreground">
              <div v-if="signatureRegions.has(sig.fieldName)" class="grid gap-0.5">
                <dt class="text-apple-ink-80">签章区域（PDF 坐标）</dt>
                <dd
                  v-for="(region, regionIndex) in signatureRegions.get(sig.fieldName)"
                  :key="regionIndex"
                  class="tabular-nums"
                >
                  第 {{ region.pageIndex + 1 }} 页 · {{ formatSignatureRegion(region.rect) }}
                </dd>
              </div>
              <div v-if="sig.signedAt" class="flex flex-wrap gap-1">
                <dt class="text-apple-ink-80">签名时间：</dt>
                <dd class="tabular-nums">{{ formatDateTime(sig.signedAt) }}</dd>
              </div>
              <div v-if="sig.issuerName" class="flex flex-wrap gap-1">
                <dt class="text-apple-ink-80">颁发者：</dt>
                <dd class="break-all">{{ sig.issuerName }}</dd>
              </div>
              <div v-if="sig.reason" class="flex flex-wrap gap-1">
                <dt class="text-apple-ink-80">签章原因：</dt>
                <dd class="break-all">{{ sig.reason }}</dd>
              </div>
              <div v-if="sig.location" class="flex flex-wrap gap-1">
                <dt class="text-apple-ink-80">签章地点：</dt>
                <dd class="break-all">{{ sig.location }}</dd>
              </div>
            </dl>

            <p
              v-if="sig.failureReason"
              class="text-[11px] font-semibold text-amber-800 dark:text-amber-300"
            >
              {{ failureReasonLabel[sig.failureReason] ?? sig.failureReason }}
            </p>
          </li>
        </ul>

        <p class="font-mono text-[11px] leading-relaxed text-muted-foreground break-all">
          检查时间 {{ new Date(verification.checkedAt).toLocaleString() }}<br />
          页数 {{ verification.pageCount }} · SHA-256 {{ verification.sha256.slice(0, 12) }}…
        </p>
      </div>
    </Transition>
  </section>
</template>
