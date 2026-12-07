<script setup lang="ts">
import { MapPin } from "@lucide/vue";
import { computed } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import type {
  CertificateStatus,
  InspectResult,
  SignatureDetail,
  SignatureLocation,
  VerificationMode,
  VerifyResult,
} from "../api";
import { formatSignatureRegion } from "../signatureRegion";
import {
  formatRegionPosition,
  getLocateMethodMeta,
  SIGNATURE_KIND_LABELS,
  signatureAppearanceLabel,
} from "./signatureLocateLabels";
import { VERIFICATION_LABELS } from "./verificationLabels";

const props = defineProps<{
  verification: VerifyResult;
  inspected: InspectResult;
}>();

const emit = defineEmits<{
  "locate-signature": [fieldName: string, pageNumber: number];
}>();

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

const inspectedLocationMap = computed(() => {
  const map = new Map<string, SignatureLocation>();
  for (const item of props.inspected.signatures ?? []) {
    if (!map.has(item.fieldName)) {
      map.set(item.fieldName, item);
    }
  }
  return map;
});

function resolveLocation(sig: SignatureDetail): SignatureLocation | undefined {
  return sig.sigLocation ?? inspectedLocationMap.value.get(sig.fieldName);
}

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

function formatDateTime(value: string | null) {
  if (!value) return null;
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString();
}
</script>

<template>
  <div
    class="grid gap-3 rounded-md border border-foreground/[0.08] bg-background p-3.5"
    aria-live="polite"
  >
    <div class="flex flex-wrap items-center gap-2">
      <StatusBadge :tone="VERIFICATION_LABELS[verification.state].tone">
        {{ VERIFICATION_LABELS[verification.state].text }}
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
          <div v-if="resolveLocation(sig)" class="grid gap-1 pb-1">
            <dt class="text-apple-ink-80">定位方式</dt>
            <dd class="grid gap-1">
              <div class="flex flex-wrap items-center gap-1.5">
                <StatusBadge :tone="getLocateMethodMeta(resolveLocation(sig)!.locateMethod).tone">
                  {{ getLocateMethodMeta(resolveLocation(sig)!.locateMethod).label }}
                </StatusBadge>
                <span class="rounded-sm border border-foreground/[0.07] bg-background px-1.5 py-0.5">
                  {{
                    SIGNATURE_KIND_LABELS[resolveLocation(sig)!.signatureKind] ??
                    resolveLocation(sig)!.signatureKind
                  }}
                </span>
                <span class="rounded-sm border border-foreground/[0.07] bg-background px-1.5 py-0.5">
                  {{ signatureAppearanceLabel(resolveLocation(sig)!) }}
                </span>
              </div>
              <p class="leading-relaxed">{{ resolveLocation(sig)!.evidence }}</p>
              <p
                v-if="resolveLocation(sig)!.anchorText"
                class="rounded-sm bg-amber-50/70 px-2 py-0.5 text-amber-900 dark:bg-amber-500/10 dark:text-amber-200"
              >
                覆盖文本：「{{ resolveLocation(sig)!.anchorText }}」
              </p>
            </dd>
          </div>
          <div v-if="resolveLocation(sig)?.regions.length" class="grid gap-1 pb-0.5">
            <dt class="text-apple-ink-80">签章区域（PDF 坐标）</dt>
            <dd
              v-for="(region, regionIndex) in resolveLocation(sig)!.regions"
              :key="regionIndex"
              class="grid gap-0.5 rounded-sm border border-foreground/[0.06] bg-background px-2 py-1 tabular-nums"
            >
              <div class="flex flex-wrap items-center justify-between gap-1.5">
                <span class="text-foreground">{{ formatRegionPosition(region) }}</span>
                <Button
                  type="button"
                  variant="secondary"
                  size="xs"
                  @click="emit('locate-signature', sig.fieldName, region.pageIndex + 1)"
                >
                  <MapPin class="size-3" />
                  定位
                </Button>
              </div>
              <span>{{ formatSignatureRegion(region.rect) }}</span>
            </dd>
          </div>
          <div v-else-if="resolveLocation(sig) && !resolveLocation(sig)!.visible" class="flex flex-wrap gap-1">
            <dt class="text-apple-ink-80">签章区域：</dt>
            <dd>无可视化章位（不可见签名）</dd>
          </div>
          <div v-else-if="signatureRegions.has(sig.fieldName)" class="grid gap-0.5">
            <dt class="text-apple-ink-80">签章区域（PDF 坐标）</dt>
            <dd
              v-for="(region, regionIndex) in signatureRegions.get(sig.fieldName)"
              :key="regionIndex"
              class="flex flex-wrap items-center justify-between gap-1.5 tabular-nums"
            >
              <span>第 {{ region.pageIndex + 1 }} 页 · {{ formatSignatureRegion(region.rect) }}</span>
              <Button
                type="button"
                variant="secondary"
                size="xs"
                @click="emit('locate-signature', sig.fieldName, region.pageIndex + 1)"
              >
                <MapPin class="size-3" />
                定位
              </Button>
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
</template>
