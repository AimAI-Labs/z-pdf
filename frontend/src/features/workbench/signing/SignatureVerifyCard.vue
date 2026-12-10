<script setup lang="ts">
import { ChevronDown, Copy, MapPin } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Collapsible, CollapsibleContent } from "@/components/ui/collapsible";
import { useClipboardCopy } from "@/lib/clipboard";
import { formatBytes } from "@/lib/format";
import type {
  CertificateStatus,
  InspectResult,
  SignatureCertificateInfo,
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

const { copy } = useClipboardCopy({ errorMessage: "复制失败，请手动选中复制。" });
const expandedRawIndexes = ref<Set<number>>(new Set());

watch(
  () => props.verification,
  () => {
    expandedRawIndexes.value = new Set();
  },
);

function toggleRawDetails(index: number) {
  const next = new Set(expandedRawIndexes.value);
  if (next.has(index)) next.delete(index);
  else next.add(index);
  expandedRawIndexes.value = next;
}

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

const signingTimeSourceLabel: Record<string, string> = {
  TIMESTAMP: "可信时间戳（TSA）",
  SIGNER_CLOCK: "签名者本机时间（/M）",
  NONE: "未提供时间",
};

const docMdpLabels: Record<number, string> = {
  1: "P=1（禁止任何修改）",
  2: "P=2（仅允许填写表单与签名）",
  3: "P=3（允许批注、填表与签名）",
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

function formatDateTime(value: string | null | undefined) {
  if (!value) return null;
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString();
}

function formatByteRange(byteRange: readonly number[]) {
  if (!byteRange.length) return null;
  return `[${byteRange.join(", ")}]`;
}

function formatContentsSize(bytes: number | null, slotBytes: number | null) {
  if (bytes === null && slotBytes === null) return null;
  if (bytes !== null && slotBytes !== null && bytes !== slotBytes) {
    return `${formatBytes(bytes)}（有效 ${bytes.toLocaleString()} B / 槽位 ${slotBytes.toLocaleString()} B）`;
  }
  const value = bytes ?? slotBytes ?? 0;
  return `${formatBytes(value)}（${value.toLocaleString()} B）`;
}

function formatPublicKey(cert: SignatureCertificateInfo) {
  if (!cert.publicKeyAlgorithm) return null;
  return cert.publicKeyBits
    ? `${cert.publicKeyAlgorithm} (${cert.publicKeyBits} bit)`
    : cert.publicKeyAlgorithm;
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
                <span
                  class="rounded-sm border border-foreground/[0.07] bg-background px-1.5 py-0.5"
                >
                  {{
                    SIGNATURE_KIND_LABELS[resolveLocation(sig)!.signatureKind] ??
                    resolveLocation(sig)!.signatureKind
                  }}
                </span>
                <span
                  class="rounded-sm border border-foreground/[0.07] bg-background px-1.5 py-0.5"
                >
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
          <div
            v-else-if="resolveLocation(sig) && !resolveLocation(sig)!.visible"
            class="flex flex-wrap gap-1"
          >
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
              <span
                >第 {{ region.pageIndex + 1 }} 页 · {{ formatSignatureRegion(region.rect) }}</span
              >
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

        <Collapsible
          v-if="sig.rawDetails"
          :open="expandedRawIndexes.has(index)"
          class="mt-1 border-t border-foreground/[0.07] pt-1.5"
        >
          <button
            type="button"
            class="flex w-full items-center justify-between gap-2 rounded-sm px-1 py-1 text-left text-[11px] font-medium text-muted-foreground transition-colors hover:bg-background hover:text-foreground"
            :aria-expanded="expandedRawIndexes.has(index)"
            @click="toggleRawDetails(index)"
          >
            <span>专业原始信息（签名字典 / CMS / X.509 证书链）</span>
            <ChevronDown
              class="size-3.5 shrink-0 transition-transform duration-200 motion-reduce:transition-none"
              :class="{ 'rotate-180': expandedRawIndexes.has(index) }"
              aria-hidden="true"
            />
          </button>

          <CollapsibleContent>
            <div class="mt-2 grid gap-2.5 text-[11px]">
              <section
                class="grid gap-1 rounded-sm border border-foreground/[0.07] bg-background p-2"
              >
                <h4 class="font-semibold text-foreground">PDF 签名字典</h4>
                <dl class="grid gap-1 text-muted-foreground">
                  <div class="flex flex-wrap gap-1">
                    <dt class="text-apple-ink-80">签名域：</dt>
                    <dd class="font-mono break-all">{{ sig.fieldName }}</dd>
                  </div>
                  <div v-if="sig.rawDetails.signatureObjRef" class="flex flex-wrap gap-1">
                    <dt class="text-apple-ink-80">签名字典对象：</dt>
                    <dd class="font-mono">{{ sig.rawDetails.signatureObjRef }}</dd>
                  </div>
                  <div
                    v-if="sig.rawDetails.filter || sig.rawDetails.subFilter"
                    class="flex flex-wrap gap-1"
                  >
                    <dt class="text-apple-ink-80">Filter / SubFilter：</dt>
                    <dd class="font-mono break-all">
                      {{ sig.rawDetails.filter ?? "-" }} / {{ sig.rawDetails.subFilter ?? "-" }}
                    </dd>
                  </div>
                  <div v-if="sig.rawDetails.rawSignDate" class="flex flex-wrap gap-1">
                    <dt class="text-apple-ink-80">原始时间（/M）：</dt>
                    <dd class="font-mono break-all">{{ sig.rawDetails.rawSignDate }}</dd>
                  </div>
                  <div v-if="sig.rawDetails.contactInfo" class="flex flex-wrap gap-1">
                    <dt class="text-apple-ink-80">联系方式：</dt>
                    <dd class="break-all">{{ sig.rawDetails.contactInfo }}</dd>
                  </div>
                  <div v-if="sig.rawDetails.docMdpPermission !== null" class="flex flex-wrap gap-1">
                    <dt class="text-apple-ink-80">DocMDP 权限：</dt>
                    <dd>
                      {{
                        docMdpLabels[sig.rawDetails.docMdpPermission] ??
                        `P=${sig.rawDetails.docMdpPermission}`
                      }}
                    </dd>
                  </div>
                  <div v-if="sig.rawDetails.byteRange.length" class="flex flex-wrap gap-1">
                    <dt class="text-apple-ink-80">ByteRange：</dt>
                    <dd class="font-mono tabular-nums break-all">
                      {{ formatByteRange(sig.rawDetails.byteRange) }}
                    </dd>
                  </div>
                  <div
                    v-if="
                      formatContentsSize(
                        sig.rawDetails.contentsBytes,
                        sig.rawDetails.contentsSlotBytes,
                      )
                    "
                    class="flex flex-wrap gap-1"
                  >
                    <dt class="text-apple-ink-80">/Contents 大小：</dt>
                    <dd class="font-mono tabular-nums">
                      {{
                        formatContentsSize(
                          sig.rawDetails.contentsBytes,
                          sig.rawDetails.contentsSlotBytes,
                        )
                      }}
                    </dd>
                  </div>
                </dl>
              </section>

              <section
                class="grid gap-1 rounded-sm border border-foreground/[0.07] bg-background p-2"
              >
                <h4 class="font-semibold text-foreground">CMS / 密码学与时间戳</h4>
                <dl class="grid gap-1 text-muted-foreground">
                  <div
                    v-if="
                      sig.rawDetails.cmsVersion !== null ||
                      sig.rawDetails.signerInfoVersion !== null
                    "
                    class="flex flex-wrap gap-1"
                  >
                    <dt class="text-apple-ink-80">CMS / SignerInfo 版本：</dt>
                    <dd class="font-mono tabular-nums">
                      v{{ sig.rawDetails.cmsVersion ?? "-" }} / v{{
                        sig.rawDetails.signerInfoVersion ?? "-"
                      }}
                    </dd>
                  </div>
                  <div
                    v-if="sig.digestAlgorithm || sig.rawDetails.digestAlgorithmOid"
                    class="flex flex-wrap gap-1"
                  >
                    <dt class="text-apple-ink-80">摘要算法：</dt>
                    <dd class="font-mono break-all">
                      {{ sig.digestAlgorithm ?? "-" }}
                      <template v-if="sig.rawDetails.digestAlgorithmOid">
                        ({{ sig.rawDetails.digestAlgorithmOid }})
                      </template>
                    </dd>
                  </div>
                  <div
                    v-if="
                      sig.rawDetails.signatureMechanismName || sig.rawDetails.signatureMechanismOid
                    "
                    class="flex flex-wrap gap-1"
                  >
                    <dt class="text-apple-ink-80">签名机制：</dt>
                    <dd class="font-mono break-all">
                      {{ sig.rawDetails.signatureMechanismName ?? sig.encryptionAlgorithm ?? "-" }}
                      <template v-if="sig.rawDetails.signatureMechanismOid">
                        ({{ sig.rawDetails.signatureMechanismOid }})
                      </template>
                    </dd>
                  </div>
                  <div class="flex flex-wrap gap-1">
                    <dt class="text-apple-ink-80">时间来源：</dt>
                    <dd>
                      {{
                        signingTimeSourceLabel[sig.rawDetails.signingTimeSource] ??
                        sig.rawDetails.signingTimeSource
                      }}
                      <template v-if="sig.rawDetails.timestampSignature">
                        · 文档级时间戳签名</template
                      >
                    </dd>
                  </div>
                  <div v-if="sig.rawDetails.hasTimestamp" class="flex flex-wrap gap-1">
                    <dt class="text-apple-ink-80">TSA 时间戳：</dt>
                    <dd class="break-all">
                      {{ formatDateTime(sig.rawDetails.timestampAt) ?? "已嵌入" }}
                      <template v-if="sig.rawDetails.timestampAuthority">
                        · {{ sig.rawDetails.timestampAuthority }}
                      </template>
                      <template v-if="sig.rawDetails.timestampImprintValid !== null">
                        ·
                        {{
                          sig.rawDetails.timestampImprintValid
                            ? "摘要印记校验通过"
                            : "摘要印记校验失败"
                        }}
                      </template>
                    </dd>
                  </div>
                  <div class="flex flex-wrap gap-1">
                    <dt class="text-apple-ink-80">嵌入吊销证据（LTV）：</dt>
                    <dd class="font-mono tabular-nums">
                      OCSP {{ sig.rawDetails.ocspCount }} · CRL {{ sig.rawDetails.crlCount }}
                    </dd>
                  </div>
                </dl>
              </section>

              <section
                v-if="sig.rawDetails.certificateChain.length || sig.rawDetails.signingCertificate"
                class="grid gap-1.5 rounded-sm border border-foreground/[0.07] bg-background p-2"
              >
                <div class="flex items-center justify-between gap-2">
                  <h4 class="font-semibold text-foreground">X.509 证书链</h4>
                  <span class="font-mono text-[10px] tabular-nums text-muted-foreground">
                    共
                    {{
                      sig.rawDetails.certificateChain.length ||
                      (sig.rawDetails.signingCertificate ? 1 : 0)
                    }}
                    级
                  </span>
                </div>

                <ol class="grid gap-1.5">
                  <li
                    v-for="(cert, certIdx) in sig.rawDetails.certificateChain.length
                      ? sig.rawDetails.certificateChain
                      : [sig.rawDetails.signingCertificate!]"
                    :key="`${cert.serialNumber ?? certIdx}-${certIdx}`"
                    class="grid gap-1 rounded-sm border border-foreground/[0.06] bg-card p-2 text-muted-foreground"
                  >
                    <div class="flex flex-wrap items-center justify-between gap-1">
                      <span class="font-medium text-foreground">
                        #{{ certIdx + 1 }} {{ cert.subjectName ?? "未知主体" }}
                      </span>
                      <div class="flex flex-wrap gap-1 text-[10px]">
                        <span
                          v-if="certIdx === 0"
                          class="rounded-sm bg-primary/10 px-1.5 py-0.5 font-medium text-primary"
                        >
                          签章证书
                        </span>
                        <span
                          v-if="cert.isCa"
                          class="rounded-sm border border-foreground/[0.08] px-1.5 py-0.5"
                        >
                          CA
                        </span>
                        <span
                          v-if="cert.selfSigned"
                          class="rounded-sm border border-foreground/[0.08] px-1.5 py-0.5"
                        >
                          自签名
                        </span>
                      </div>
                    </div>

                    <div v-if="cert.subjectDn" class="flex items-start justify-between gap-1">
                      <span class="font-mono text-[10px] break-all"
                        >主体 DN：{{ cert.subjectDn }}</span
                      >
                      <Button
                        type="button"
                        variant="ghost"
                        size="xs"
                        class="h-5 shrink-0 px-1"
                        title="复制主体 DN"
                        @click="void copy(cert.subjectDn, undefined, '已复制证书主体 DN。')"
                      >
                        <Copy class="size-2.5" />
                      </Button>
                    </div>
                    <div v-if="cert.issuerDn" class="font-mono text-[10px] break-all">
                      颁发者 DN：{{ cert.issuerDn }}
                    </div>
                    <div class="flex flex-wrap gap-x-2.5 gap-y-0.5 font-mono text-[10px]">
                      <span v-if="cert.serialNumber">序列号：{{ cert.serialNumber }}</span>
                      <span>X.509 v{{ cert.version }}</span>
                      <span v-if="formatPublicKey(cert)">公钥：{{ formatPublicKey(cert) }}</span>
                      <span v-if="cert.signatureAlgorithm">
                        算法：{{ cert.signatureAlgorithm }}
                        <template v-if="cert.signatureAlgorithmOid">
                          ({{ cert.signatureAlgorithmOid }})
                        </template>
                      </span>
                    </div>
                    <div v-if="cert.notBefore || cert.notAfter" class="tabular-nums text-[10px]">
                      有效期：{{ formatDateTime(cert.notBefore) ?? "-" }} 至
                      {{ formatDateTime(cert.notAfter) ?? "-" }}
                    </div>
                    <div v-if="cert.keyUsage.length" class="font-mono text-[10px] break-all">
                      密钥用途：{{ cert.keyUsage.join(", ") }}
                    </div>
                    <div
                      v-if="cert.extendedKeyUsage.length"
                      class="font-mono text-[10px] break-all"
                    >
                      扩展用途：{{ cert.extendedKeyUsage.join(", ") }}
                    </div>
                    <div
                      v-if="cert.sha256Fingerprint"
                      class="flex items-start justify-between gap-1"
                    >
                      <span class="font-mono text-[10px] break-all">
                        SHA-256 指纹：{{ cert.sha256Fingerprint }}
                      </span>
                      <Button
                        type="button"
                        variant="ghost"
                        size="xs"
                        class="h-5 shrink-0 px-1"
                        title="复制 SHA-256 指纹"
                        @click="
                          void copy(cert.sha256Fingerprint, undefined, '已复制证书 SHA-256 指纹。')
                        "
                      >
                        <Copy class="size-2.5" />
                      </Button>
                    </div>
                  </li>
                </ol>
              </section>
            </div>
          </CollapsibleContent>
        </Collapsible>
      </li>
    </ul>

    <p class="font-mono text-[11px] leading-relaxed text-muted-foreground break-all">
      检查时间 {{ new Date(verification.checkedAt).toLocaleString() }}<br />
      页数 {{ verification.pageCount }} · SHA-256 {{ verification.sha256.slice(0, 12) }}…
    </p>
  </div>
</template>
