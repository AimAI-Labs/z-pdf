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
import {
  getLocateMethodMeta,
  SIGNATURE_KIND_LABELS,
  signatureAppearanceLabel,
} from "./signatureLocateLabels";
import {
  explainBasicConstraints,
  explainByteRange,
  explainCertValidity,
  explainCertVersion,
  explainCmsVersion,
  explainDigestAlgorithm,
  explainDocMdp,
  explainFilter,
  explainKeyUsage,
  explainPdfDate,
  explainSignatureMechanism,
  explainSignerInfoVersion,
  explainSigningTimeSource,
  explainSubFilter,
  normalizeEkuRawAndExplain,
} from "./signatureRawLabels";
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
const expandedRawDictIndexes = ref<Set<number>>(new Set());

watch(
  () => props.verification,
  () => {
    expandedRawIndexes.value = new Set();
    expandedRawDictIndexes.value = new Set();
  },
);

function toggleRawDetails(index: number) {
  const next = new Set(expandedRawIndexes.value);
  if (next.has(index)) next.delete(index);
  else next.add(index);
  expandedRawIndexes.value = next;
}

function toggleRawDict(index: number) {
  const next = new Set(expandedRawDictIndexes.value);
  if (next.has(index)) next.delete(index);
  else next.add(index);
  expandedRawDictIndexes.value = next;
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

function explainPublicKey(cert: SignatureCertificateInfo): string {
  if (!cert.publicKeyAlgorithm) return "未读取到公钥参数";
  const algo = cert.publicKeyAlgorithm.toUpperCase();
  const bits = cert.publicKeyBits;
  if (algo.includes("RSA")) {
    return bits ? `RSA 非对称公钥（密钥模长 ${bits} 位）` : "RSA 非对称公钥";
  }
  if (algo.includes("EC")) {
    return bits ? `椭圆曲线（ECC）公钥（曲线位宽 ${bits} 位）` : "椭圆曲线（ECC）公钥";
  }
  if (algo.includes("DSA")) {
    return bits ? `DSA 公钥（${bits} 位）` : "DSA 公钥";
  }
  return bits ? `${cert.publicKeyAlgorithm} 公钥（${bits} 位）` : `${cert.publicKeyAlgorithm} 公钥`;
}

function certEkuPairs(cert: SignatureCertificateInfo) {
  const source =
    cert.extendedKeyUsageOids && cert.extendedKeyUsageOids.length > 0
      ? cert.extendedKeyUsageOids
      : cert.extendedKeyUsage;
  return source.map((item) => normalizeEkuRawAndExplain(item));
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
          <div v-if="resolveLocation(sig)" class="flex flex-wrap items-center gap-1.5 pb-1">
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
            <Button
              v-for="(region, regionIndex) in resolveLocation(sig)!.regions"
              :key="regionIndex"
              type="button"
              variant="secondary"
              size="xs"
              @click="emit('locate-signature', sig.fieldName, region.pageIndex + 1)"
            >
              <MapPin class="size-3" />
              定位第 {{ region.pageIndex + 1 }} 页
            </Button>
          </div>
          <div
            v-else-if="signatureRegions.has(sig.fieldName)"
            class="flex flex-wrap items-center gap-1.5 pb-1"
          >
            <Button
              v-for="(region, regionIndex) in signatureRegions.get(sig.fieldName)"
              :key="regionIndex"
              type="button"
              variant="secondary"
              size="xs"
              @click="emit('locate-signature', sig.fieldName, region.pageIndex + 1)"
            >
              <MapPin class="size-3" />
              定位第 {{ region.pageIndex + 1 }} 页
            </Button>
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
              <div
                class="flex flex-wrap items-center justify-between gap-2 rounded-sm bg-background/70 px-2 py-1 text-[10px] text-muted-foreground"
              >
                <span class="font-medium text-foreground">原始值 ↔ 解释对照</span>
                <span>每项均保留 PDF / ASN.1 / OID 原始值并附对应中文解析</span>
              </div>

              <section
                class="grid gap-1.5 rounded-sm border border-foreground/[0.07] bg-background p-2"
              >
                <h4 class="font-semibold text-foreground">PDF 签名字典</h4>
                <dl class="grid gap-1.5 text-muted-foreground">
                  <div class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5">
                    <dt class="text-[10px] font-medium text-apple-ink-80">签名域（/T）</dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono break-all text-foreground">{{ sig.fieldName }}</span>
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        AcroForm 签名字段全限定名
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="sig.rawDetails.signatureObjRef"
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">签名字典对象（/V）</dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono text-foreground">{{
                          sig.rawDetails.signatureObjRef
                        }}</span>
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        PDF 间接对象引用（对象号 + 代数）
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="sig.rawDetails.filter"
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">签名处理器（/Filter）</dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono break-all text-foreground"
                          >/{{ sig.rawDetails.filter }}</span
                        >
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{ explainFilter(sig.rawDetails.filter) }}
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="sig.rawDetails.subFilter"
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">
                      编码子类型（/SubFilter）
                    </dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono break-all text-foreground"
                          >/{{ sig.rawDetails.subFilter }}</span
                        >
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{ explainSubFilter(sig.rawDetails.subFilter) }}
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="sig.rawDetails.rawSignDate"
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">声明签名时间（/M）</dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono break-all text-foreground">{{
                          sig.rawDetails.rawSignDate
                        }}</span>
                      </div>
                      <div class="text-[10px] tabular-nums">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{ explainPdfDate(sig.rawDetails.rawSignDate) }}
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="sig.reason || sig.location || sig.rawDetails.contactInfo"
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">
                      字典声明属性（/Reason · /Location · /ContactInfo）
                    </dt>
                    <dd class="grid gap-0.5">
                      <div class="font-mono text-[10px] break-all text-foreground">
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 font-sans text-[9px]">
                          原始
                        </span>
                        <template v-if="sig.reason">/Reason={{ sig.reason }} </template>
                        <template v-if="sig.location">/Location={{ sig.location }} </template>
                        <template v-if="sig.rawDetails.contactInfo">
                          /ContactInfo={{ sig.rawDetails.contactInfo }}
                        </template>
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        签章声明的签署原因、地点或联系信息（未受密码学证书强绑定，由签章软件写入）
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="sig.rawDetails.docMdpPermission !== null"
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">
                      认证权限（/Reference /DocMDP /P）
                    </dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono text-foreground"
                          >/P {{ sig.rawDetails.docMdpPermission }}</span
                        >
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{ explainDocMdp(sig.rawDetails.docMdpPermission) }}
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="sig.rawDetails.byteRange.length"
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">
                      签名字节范围（/ByteRange）
                    </dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono tabular-nums break-all text-foreground">
                          {{ formatByteRange(sig.rawDetails.byteRange) }}
                        </span>
                      </div>
                      <div class="text-[10px] tabular-nums">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{ explainByteRange(sig.rawDetails.byteRange) }}
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="
                      formatContentsSize(
                        sig.rawDetails.contentsBytes,
                        sig.rawDetails.contentsSlotBytes,
                      )
                    "
                    class="grid gap-0.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">CMS 载荷（/Contents）</dt>
                    <dd class="grid gap-0.5">
                      <div class="font-mono text-[10px] break-all text-foreground">
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 font-sans text-[9px]">
                          原始
                        </span>
                        <template v-if="sig.rawDetails.contentsHexPreview">
                          &lt;{{ sig.rawDetails.contentsHexPreview }}&gt;
                        </template>
                        <template v-else>
                          effective={{ sig.rawDetails.contentsBytes ?? 0 }} B, slot={{
                            sig.rawDetails.contentsSlotBytes ?? 0
                          }}
                          B
                        </template>
                      </div>
                      <div class="text-[10px] tabular-nums">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{
                          formatContentsSize(
                            sig.rawDetails.contentsBytes,
                            sig.rawDetails.contentsSlotBytes,
                          )
                        }}（DER 编码的 PKCS#7 / CMS 签名二进制流；末尾 00 为预留补零槽位）
                      </div>
                    </dd>
                  </div>
                </dl>

                <div
                  v-if="sig.rawDetails.rawSigDictionary"
                  class="mt-1 border-t border-foreground/[0.06] pt-1.5"
                >
                  <div class="flex items-center justify-between gap-2">
                    <button
                      type="button"
                      class="flex items-center gap-1 text-[10px] font-medium text-muted-foreground hover:text-foreground"
                      :aria-expanded="expandedRawDictIndexes.has(index)"
                      @click="toggleRawDict(index)"
                    >
                      <ChevronDown
                        class="size-3 transition-transform duration-200 motion-reduce:transition-none"
                        :class="{ 'rotate-180': expandedRawDictIndexes.has(index) }"
                        aria-hidden="true"
                      />
                      <span>
                        {{
                          expandedRawDictIndexes.has(index)
                            ? "收起原始 PDF 签名字典源码"
                            : "查看原始 PDF 签名字典源码"
                        }}
                      </span>
                    </button>
                    <Button
                      type="button"
                      variant="ghost"
                      size="xs"
                      class="h-5 px-1.5 text-[10px]"
                      @click="
                        void copy(
                          sig.rawDetails.rawSigDictionary!,
                          undefined,
                          '已复制原始签名字典。',
                        )
                      "
                    >
                      <Copy class="size-2.5" />
                      复制源码
                    </Button>
                  </div>
                  <pre
                    v-if="expandedRawDictIndexes.has(index)"
                    class="mt-1.5 max-h-48 overflow-auto rounded-sm border border-foreground/[0.06] bg-card p-2 font-mono text-[10px] leading-relaxed text-foreground"
                    >{{ sig.rawDetails.rawSigDictionary }}</pre>
                </div>
              </section>

              <section
                class="grid gap-1.5 rounded-sm border border-foreground/[0.07] bg-background p-2"
              >
                <h4 class="font-semibold text-foreground">CMS / 密码学与时间戳</h4>
                <dl class="grid gap-1.5 text-muted-foreground">
                  <div
                    v-if="
                      sig.rawDetails.cmsVersion !== null ||
                      sig.rawDetails.signerInfoVersion !== null
                    "
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">CMS / SignerInfo 版本</dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono tabular-nums text-foreground">
                          SignedData.version={{ sig.rawDetails.cmsVersion ?? "-" }} ·
                          SignerInfo.version={{ sig.rawDetails.signerInfoVersion ?? "-" }}
                        </span>
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{ explainCmsVersion(sig.rawDetails.cmsVersion) }}；{{
                          explainSignerInfoVersion(sig.rawDetails.signerInfoVersion)
                        }}
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="sig.digestAlgorithm || sig.rawDetails.digestAlgorithmOid"
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">摘要算法（Digest）</dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono break-all text-foreground">
                          OID={{ sig.rawDetails.digestAlgorithmOid ?? "-" }}
                          <template v-if="sig.digestAlgorithm">
                            ({{ sig.digestAlgorithm }})
                          </template>
                        </span>
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{
                          explainDigestAlgorithm(
                            sig.rawDetails.digestAlgorithmOid,
                            sig.digestAlgorithm,
                          )
                        }}
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="
                      sig.rawDetails.signatureMechanismName ||
                      sig.rawDetails.signatureMechanismOid ||
                      sig.encryptionAlgorithm
                    "
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">
                      签名机制（SignatureAlgorithm）
                    </dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono break-all text-foreground">
                          OID={{ sig.rawDetails.signatureMechanismOid ?? "-" }} ·
                          {{
                            sig.rawDetails.signatureMechanismName ?? sig.encryptionAlgorithm ?? "-"
                          }}
                        </span>
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{
                          explainSignatureMechanism(
                            sig.rawDetails.signatureMechanismOid,
                            sig.rawDetails.signatureMechanismName ?? sig.encryptionAlgorithm,
                          )
                        }}
                      </div>
                    </dd>
                  </div>

                  <div class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5">
                    <dt class="text-[10px] font-medium text-apple-ink-80">签名时间来源</dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono text-foreground">
                          source={{ sig.rawDetails.signingTimeSource }}, isTsp={{
                            sig.rawDetails.timestampSignature
                          }}
                        </span>
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{
                          explainSigningTimeSource(
                            sig.rawDetails.signingTimeSource,
                            sig.rawDetails.timestampSignature,
                          )
                        }}
                      </div>
                    </dd>
                  </div>

                  <div
                    v-if="sig.rawDetails.hasTimestamp"
                    class="grid gap-0.5 border-b border-foreground/[0.05] pb-1.5"
                  >
                    <dt class="text-[10px] font-medium text-apple-ink-80">
                      TSA 时间戳令牌（RFC 3161）
                    </dt>
                    <dd class="grid gap-0.5">
                      <div class="font-mono text-[10px] break-all text-foreground">
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 font-sans text-[9px]">
                          原始
                        </span>
                        genTime={{ sig.rawDetails.timestampAt ?? "embedded" }}
                        <template v-if="sig.rawDetails.timestampImprintValid !== null">
                          · imprintValid={{ sig.rawDetails.timestampImprintValid }}
                        </template>
                      </div>
                      <div class="text-[10px] break-all">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{ formatDateTime(sig.rawDetails.timestampAt) ?? "已嵌入时间戳" }}
                        <template v-if="sig.rawDetails.timestampAuthority">
                          · 授时机构：{{ sig.rawDetails.timestampAuthority }}
                        </template>
                        <template v-if="sig.rawDetails.timestampImprintValid !== null">
                          ·
                          {{
                            sig.rawDetails.timestampImprintValid
                              ? "时间戳摘要印记（MessageImprint）校验通过"
                              : "时间戳摘要印记校验失败"
                          }}
                        </template>
                      </div>
                    </dd>
                  </div>

                  <div class="grid gap-0.5">
                    <dt class="text-[10px] font-medium text-apple-ink-80">嵌入吊销证据（LTV）</dt>
                    <dd class="grid gap-0.5">
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始
                        </span>
                        <span class="font-mono tabular-nums text-foreground">
                          ocspCount={{ sig.rawDetails.ocspCount }}, crlCount={{
                            sig.rawDetails.crlCount
                          }}
                        </span>
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{
                          sig.rawDetails.ocspCount > 0 || sig.rawDetails.crlCount > 0
                            ? `签章内部已嵌入 ${sig.rawDetails.ocspCount} 份 OCSP 响应与 ${sig.rawDetails.crlCount} 份 CRL 吊销列表，支持离线长期验证`
                            : "签章内未嵌入 OCSP / CRL 离线吊销证据（需依赖外网或 /DSS 字典补充）"
                        }}
                      </div>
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

                <ol class="grid gap-2">
                  <li
                    v-for="(cert, certIdx) in sig.rawDetails.certificateChain.length
                      ? sig.rawDetails.certificateChain
                      : [sig.rawDetails.signingCertificate!]"
                    :key="`${cert.serialNumber ?? certIdx}-${certIdx}`"
                    class="grid gap-1.5 rounded-sm border border-foreground/[0.06] bg-card p-2 text-muted-foreground"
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

                    <div
                      v-if="cert.subjectDn"
                      class="grid gap-0.5 border-b border-foreground/[0.05] pb-1"
                    >
                      <div class="flex items-start justify-between gap-1">
                        <div class="text-[10px] break-all">
                          <span
                            class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground"
                          >
                            原始 Subject DN
                          </span>
                          <span class="font-mono text-foreground">{{ cert.subjectDn }}</span>
                        </div>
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
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        主体识别名：{{ cert.subjectName ?? cert.subjectDn }}
                      </div>
                    </div>

                    <div
                      v-if="cert.issuerDn"
                      class="grid gap-0.5 border-b border-foreground/[0.05] pb-1"
                    >
                      <div class="text-[10px] break-all">
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始 Issuer DN
                        </span>
                        <span class="font-mono text-foreground">{{ cert.issuerDn }}</span>
                      </div>
                      <div class="text-[10px]">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        签发机构：{{ cert.issuerName ?? cert.issuerDn }}
                      </div>
                    </div>

                    <div class="grid gap-1 border-b border-foreground/[0.05] pb-1 text-[10px]">
                      <div v-if="cert.serialNumber" class="break-all">
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始 Serial (Hex)
                        </span>
                        <span class="font-mono text-foreground">{{ cert.serialNumber }}</span>
                      </div>
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始版本
                        </span>
                        <span class="font-mono text-foreground">{{
                          explainCertVersion(cert.version).raw
                        }}</span>
                        <span class="mx-1 text-muted-foreground">→</span>
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{ explainCertVersion(cert.version).label }}
                      </div>
                      <div>
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始基本约束
                        </span>
                        <span class="font-mono text-foreground">{{
                          explainBasicConstraints(cert.basicConstraints, cert.isCa, cert.selfSigned)
                            .raw
                        }}</span>
                        <span class="mx-1 text-muted-foreground">→</span>
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{
                          explainBasicConstraints(cert.basicConstraints, cert.isCa, cert.selfSigned)
                            .label
                        }}
                      </div>
                    </div>

                    <div class="grid gap-1 border-b border-foreground/[0.05] pb-1 text-[10px]">
                      <div v-if="formatPublicKey(cert)">
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始公钥
                        </span>
                        <span class="font-mono text-foreground">{{ formatPublicKey(cert) }}</span>
                        <span class="mx-1 text-muted-foreground">→</span>
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{ explainPublicKey(cert) }}
                      </div>
                      <div
                        v-if="cert.signatureAlgorithm || cert.signatureAlgorithmOid"
                        class="break-all"
                      >
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          原始签名算法
                        </span>
                        <span class="font-mono text-foreground">
                          OID={{ cert.signatureAlgorithmOid ?? "-" }}
                          <template v-if="cert.signatureAlgorithm">
                            ({{ cert.signatureAlgorithm }})
                          </template>
                        </span>
                        <span class="mx-1 text-muted-foreground">→</span>
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{
                          explainSignatureMechanism(
                            cert.signatureAlgorithmOid,
                            cert.signatureAlgorithm,
                          )
                        }}
                      </div>
                    </div>

                    <div
                      v-if="cert.notBefore || cert.notAfter"
                      class="grid gap-0.5 border-b border-foreground/[0.05] pb-1 text-[10px]"
                    >
                      <div class="font-mono break-all text-foreground">
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 font-sans text-[9px]">
                          原始 UTC
                        </span>
                        {{ cert.notBefore ?? "-" }} ~ {{ cert.notAfter ?? "-" }}
                      </div>
                      <div class="tabular-nums">
                        <span
                          class="mr-1 rounded bg-primary/10 px-1 py-0.5 text-[9px] text-primary"
                        >
                          解释
                        </span>
                        {{ explainCertValidity(cert.notBefore, cert.notAfter) }}
                      </div>
                    </div>

                    <div
                      v-if="cert.keyUsage.length"
                      class="grid gap-0.5 border-b border-foreground/[0.05] pb-1 text-[10px]"
                    >
                      <span class="font-medium text-apple-ink-80">密钥用途（KeyUsage）对照</span>
                      <ul class="grid gap-0.5">
                        <li
                          v-for="usage in cert.keyUsage"
                          :key="usage"
                          class="flex flex-wrap items-baseline gap-1"
                        >
                          <span class="font-mono text-foreground">{{ usage }}</span>
                          <span>→ {{ explainKeyUsage(usage) }}</span>
                        </li>
                      </ul>
                    </div>

                    <div
                      v-if="certEkuPairs(cert).length"
                      class="grid gap-0.5 border-b border-foreground/[0.05] pb-1 text-[10px]"
                    >
                      <span class="font-medium text-apple-ink-80"
                        >扩展密钥用途（ExtendedKeyUsage）对照</span
                      >
                      <ul class="grid gap-0.5">
                        <li
                          v-for="eku in certEkuPairs(cert)"
                          :key="eku.raw"
                          class="flex flex-wrap items-baseline gap-1"
                        >
                          <span class="font-mono text-foreground">{{ eku.raw }}</span>
                          <span>→ {{ eku.label }}</span>
                        </li>
                      </ul>
                    </div>

                    <div
                      v-if="cert.sha256Fingerprint"
                      class="flex items-start justify-between gap-1 text-[10px]"
                    >
                      <span class="break-all">
                        <span class="mr-1 rounded bg-muted px-1 py-0.5 text-[9px] text-foreground">
                          SHA-256 指纹
                        </span>
                        <span class="font-mono text-foreground">{{ cert.sha256Fingerprint }}</span>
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
