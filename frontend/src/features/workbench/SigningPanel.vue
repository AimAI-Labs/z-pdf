<script setup lang="ts">
import { ImagePlus, ShieldCheck, Stamp, X } from "@lucide/vue";
import { computed, onBeforeUnmount, ref, shallowRef, useTemplateRef, watch } from "vue";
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
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import {
  errorText,
  mockStampPdf,
  signPdf,
  verifyPdf,
  type BinaryPdfResult,
  type CertificateStatus,
  type InspectResult,
  type MockStampLocateMode,
  type MockStampResult,
  type SignaturePlacement,
  type VerificationMode,
  type VerificationState,
  type VerifyResult,
} from "./api";
import { renderMockSealDataUrl } from "./mockSealPreview";
import { formatSignatureRegion } from "./signatureRegion";

const AUTO_SIGNATURE_FIELD = "__zpdf_auto_sig_field__";
const MAX_SEAL_IMAGE_BYTES = 2 * 1024 * 1024;

const props = defineProps<{
  snapshotKey: string;
  cacheKey?: string;
  bytes: Uint8Array;
  filename: string;
  inspected: InspectResult;
  signedByWorkbench: boolean;
  mockStampedByWorkbench?: boolean;
  enabled: boolean;
  writeEnabled: boolean;
  canMockStamp: boolean;
  blocked: boolean;
  unsaved: boolean;
  placement?: SignaturePlacement;
}>();

const emit = defineEmits<{
  submitting: [boolean];
  signed: [BinaryPdfResult];
  "mock-stamped": [MockStampResult];
}>();

const signing = ref(false);
const verifying = ref(false);
const mocking = ref(false);
const verification = shallowRef<VerifyResult>();
const lifetime = new AbortController();

// 模拟盖章状态
const sealSource = ref<"builtin" | "upload">("builtin");
const sealText = ref("模拟测试专用章");
const sealSubText = ref("电子签章模拟");
const customSealFile = shallowRef<File | null>(null);
const customSealPreviewUrl = ref<string>("");
const sealFileInput = useTemplateRef<HTMLInputElement>("sealFileInput");

const locateMode = ref<MockStampLocateMode>("AUTO");
const signatureFieldName = ref<string>(AUTO_SIGNATURE_FIELD);
const stampKey = ref("");
const stampWidth = ref(110);
const stampHeight = ref(110);
const allPage = ref(false);
const attachSignature = ref(true);
const signerName = ref("");
const signReason = ref("");
const signLocation = ref("");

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

const signatureFields = computed(() =>
  props.inspected.fields.filter((field) => field.kind === "SIGNATURE"),
);

const builtinPreviewUrl = computed(() => renderMockSealDataUrl(sealText.value, sealSubText.value));

const activeSealPreviewUrl = computed(() =>
  sealSource.value === "upload" ? customSealPreviewUrl.value : builtinPreviewUrl.value,
);

const canSubmit = computed(
  () =>
    !props.blocked &&
    !props.unsaved &&
    !signing.value &&
    !verifying.value &&
    !mocking.value &&
    props.enabled &&
    props.inspected.capabilities.canSign,
);

const mockStampValidationMessage = computed(() => {
  if (!props.writeEnabled) return "当前环境已关闭 PDF 写入，无法执行模拟盖章。";
  if (!props.canMockStamp) return "当前 PDF 格式（如 XFA 动态表单）不支持模拟盖章。";
  if (props.unsaved) return "请先应用或放弃当前字段修改，再执行模拟盖章。";
  if (sealSource.value === "upload" && !customSealFile.value) {
    return "请选择一张 PNG 或 JPEG 印章图片，或切回内置模拟公章。";
  }
  if (locateMode.value === "KEYWORD" && !stampKey.value.trim()) {
    return "关键字定位模式下请填写要匹配的 PDF 文本关键字。";
  }
  if (locateMode.value === "PLACEMENT" && !props.placement) {
    return "坐标定位模式下请在左侧预览页框选章位或输入坐标。";
  }
  if (locateMode.value === "UNSIGNED_FIELD" && signatureFields.value.length === 0) {
    return "当前 PDF 未检测到签名域，可切换为「自动定位」或「关键字/坐标」模式。";
  }
  return "";
});

const canSubmitMockStamp = computed(
  () =>
    !props.blocked &&
    !signing.value &&
    !verifying.value &&
    !mocking.value &&
    props.canMockStamp &&
    !props.unsaved &&
    !mockStampValidationMessage.value,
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

function revokeCustomSealUrl() {
  if (customSealPreviewUrl.value) {
    URL.revokeObjectURL(customSealPreviewUrl.value);
    customSealPreviewUrl.value = "";
  }
}

function clearCustomSeal() {
  revokeCustomSealUrl();
  customSealFile.value = null;
}

function triggerSealFilePick() {
  sealFileInput.value?.click();
}

function onSealFileSelected(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (!file) return;
  const lower = file.name.toLowerCase();
  const typeOk =
    file.type === "image/png" ||
    file.type === "image/jpeg" ||
    lower.endsWith(".png") ||
    lower.endsWith(".jpg") ||
    lower.endsWith(".jpeg");
  if (!typeOk) {
    toast.error("仅支持 PNG 或 JPEG 格式的印章图片。");
    return;
  }
  if (file.size === 0 || file.size > MAX_SEAL_IMAGE_BYTES) {
    toast.error("印章图片大小须在 2 MiB 以内。");
    return;
  }
  revokeCustomSealUrl();
  customSealFile.value = file;
  customSealPreviewUrl.value = URL.createObjectURL(file);
  sealSource.value = "upload";
}

watch(
  () => props.snapshotKey,
  () => {
    verification.value = undefined;
    signatureFieldName.value = AUTO_SIGNATURE_FIELD;
  },
);

async function executeSign() {
  if (!canSubmit.value) return;
  signing.value = true;
  emit("submitting", true);
  try {
    const result = await signPdf(
      props.bytes,
      props.filename,
      props.placement,
      lifetime.signal,
      props.cacheKey,
    );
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

async function executeMockStamp() {
  if (!canSubmitMockStamp.value) return;
  mocking.value = true;
  emit("submitting", true);
  try {
    const resolvedWidth = Number.isFinite(stampWidth.value)
      ? Math.min(400, Math.max(24, stampWidth.value))
      : 110;
    const resolvedHeight = Number.isFinite(stampHeight.value)
      ? Math.min(400, Math.max(24, stampHeight.value))
      : 110;

    const result = await mockStampPdf(
      props.bytes,
      props.filename,
      {
        locateMode: locateMode.value,
        stampKey: stampKey.value.trim() || undefined,
        allPage: allPage.value,
        placement: props.placement,
        attachSignature: attachSignature.value,
        signatureFieldName:
          signatureFieldName.value !== AUTO_SIGNATURE_FIELD ? signatureFieldName.value : undefined,
        sealText: sealText.value,
        sealSubText: sealSubText.value,
        signerName: signerName.value.trim() || undefined,
        reason: signReason.value.trim() || undefined,
        location: signLocation.value.trim() || undefined,
        stampWidth: resolvedWidth,
        stampHeight: resolvedHeight,
      },
      sealSource.value === "upload" ? customSealFile.value : null,
      lifetime.signal,
      props.cacheKey,
    );
    if (!lifetime.signal.aborted) {
      emit("mock-stamped", result);
    }
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      toast.error(errorText(failure));
    }
  } finally {
    mocking.value = false;
    emit("submitting", false);
  }
}

async function runVerify() {
  if (props.blocked || signing.value || verifying.value || mocking.value) return;
  const snapshotKey = props.snapshotKey;
  verifying.value = true;
  try {
    const result = await verifyPdf(props.bytes, props.filename, lifetime.signal, props.cacheKey);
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
  revokeCustomSealUrl();
  if (signing.value || mocking.value) emit("submitting", false);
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
      v-else-if="mockStampedByWorkbench"
      class="rounded-md border border-emerald-600/20 bg-emerald-50/80 px-3.5 py-2.5 text-[13px] leading-relaxed text-emerald-900 dark:border-emerald-400/30 dark:bg-emerald-500/12 dark:text-emerald-200"
    >
      当前 PDF 已完成模拟盖章；可点击下方「检查签名 / 验签」查看签名详情或下载保存。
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
          <Button
            type="button"
            variant="default"
            size="sm"
            :disabled="signing || verifying || mocking"
          >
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
        :disabled="blocked || signing || verifying || mocking"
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
      当前环境未开放正式签章提交（可使用下方模拟盖章功能）。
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

    <hr class="my-1 border-foreground/[0.08]" />

    <!-- 模拟盖章区域 -->
    <section class="grid gap-3.5" aria-label="模拟盖章">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <h3 class="text-[14px] font-semibold tracking-[-0.014em] text-foreground">模拟盖章</h3>
        <StatusBadge>本地模拟</StatusBadge>
      </div>

      <p class="text-[12px] leading-relaxed text-muted-foreground">
        在 PDF
        中叠加印章图像，支持自动匹配未签名域、关键字定位、画布框选坐标及全页盖章，并可选择写入自签名测试证书的真实
        CMS 数字签名。
      </p>

      <p
        v-if="inspected.hasSignature"
        class="rounded-md border border-amber-600/20 bg-amber-50/70 px-3 py-2 text-[12px] leading-relaxed text-amber-900 dark:border-amber-400/25 dark:bg-amber-500/10 dark:text-amber-200"
      >
        当前文档已有签名：若开启数字签名将以增量修订方式追加多重签名；若仅叠加可视化印章，原有签名将显示“签名后有未受保护修改”。
      </p>

      <!-- 印章样式与预览 -->
      <div class="grid gap-2.5 rounded-md border border-foreground/[0.08] bg-background p-3">
        <div class="flex items-center justify-between gap-2">
          <span class="text-[12px] font-medium text-foreground">印章图像</span>
          <div
            class="inline-flex rounded-sm border border-foreground/[0.1] bg-card p-0.5 text-[11px]"
          >
            <button
              type="button"
              class="rounded-[2px] px-2 py-0.5 transition-colors"
              :class="
                sealSource === 'builtin'
                  ? 'bg-primary text-primary-foreground'
                  : 'text-muted-foreground hover:text-foreground'
              "
              @click="sealSource = 'builtin'"
            >
              内置公章
            </button>
            <button
              type="button"
              class="rounded-[2px] px-2 py-0.5 transition-colors"
              :class="
                sealSource === 'upload'
                  ? 'bg-primary text-primary-foreground'
                  : 'text-muted-foreground hover:text-foreground'
              "
              @click="sealSource = 'upload'"
            >
              上传图片
            </button>
          </div>
        </div>

        <input
          ref="sealFileInput"
          type="file"
          accept="image/png,image/jpeg,.png,.jpg,.jpeg"
          class="sr-only"
          @change="onSealFileSelected"
        />

        <div class="flex items-start gap-3">
          <div
            class="seal-preview-box flex size-[76px] shrink-0 items-center justify-center overflow-hidden rounded-sm border border-foreground/[0.08]"
          >
            <img
              v-if="activeSealPreviewUrl"
              :src="activeSealPreviewUrl"
              alt="印章预览"
              class="max-h-full max-w-full object-contain p-1"
            />
            <span v-else class="px-1 text-center text-[11px] text-muted-foreground">未选择</span>
          </div>

          <div v-if="sealSource === 'builtin'" class="grid min-w-0 flex-1 gap-2">
            <label class="grid gap-1">
              <span class="text-[11px] text-muted-foreground">公章环排文字</span>
              <input
                v-model="sealText"
                type="text"
                maxlength="24"
                placeholder="模拟测试专用章"
                class="h-8 w-full rounded-sm border border-input bg-card px-2.5 text-[12px] text-foreground outline-none focus-visible:border-ring focus-visible:ring-1 focus-visible:ring-ring"
              />
            </label>
            <label class="grid gap-1">
              <span class="text-[11px] text-muted-foreground">底部横排文字（可清空）</span>
              <input
                v-model="sealSubText"
                type="text"
                maxlength="16"
                placeholder="电子签章模拟"
                class="h-8 w-full rounded-sm border border-input bg-card px-2.5 text-[12px] text-foreground outline-none focus-visible:border-ring focus-visible:ring-1 focus-visible:ring-ring"
              />
            </label>
          </div>

          <div v-else class="grid min-w-0 flex-1 gap-2">
            <div class="flex flex-wrap items-center gap-1.5">
              <Button type="button" variant="outline" size="sm" @click="triggerSealFilePick">
                <ImagePlus class="size-3.5" />
                {{ customSealFile ? "更换图片" : "选择 PNG / JPG" }}
              </Button>
              <Button
                v-if="customSealFile"
                type="button"
                variant="ghost"
                size="sm"
                @click="clearCustomSeal"
              >
                <X class="size-3.5" />
                清除
              </Button>
            </div>
            <p class="truncate text-[11px] text-muted-foreground">
              {{
                customSealFile ? customSealFile.name : "支持透明背景 PNG 或 JPEG，大小 ≤ 2 MiB。"
              }}
            </p>
          </div>
        </div>
      </div>

      <!-- 定位方式与尺寸 -->
      <div class="grid gap-2.5 rounded-md border border-foreground/[0.08] bg-background p-3">
        <div class="grid gap-1">
          <span class="text-[12px] font-medium text-foreground">盖章定位方式</span>
          <Select v-model="locateMode">
            <SelectTrigger class="h-8 w-full bg-card text-[12px]">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              <SelectItem value="AUTO">自动（未签名域 → 坐标 → 关键字 → 末页）</SelectItem>
              <SelectItem value="UNSIGNED_FIELD">已有未签名域</SelectItem>
              <SelectItem value="KEYWORD">关键字定位（stampKey）</SelectItem>
              <SelectItem value="PLACEMENT">画布框选 / 手动坐标</SelectItem>
            </SelectContent>
          </Select>
        </div>

        <div
          v-if="
            locateMode === 'UNSIGNED_FIELD' || (locateMode === 'AUTO' && signatureFields.length > 0)
          "
          class="grid gap-1"
        >
          <span class="text-[11px] text-muted-foreground">目标签名域</span>
          <Select v-model="signatureFieldName">
            <SelectTrigger class="h-8 w-full bg-card text-[12px]">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              <SelectItem :value="AUTO_SIGNATURE_FIELD">自动匹配首个未签名域</SelectItem>
              <SelectItem
                v-for="field in signatureFields"
                :key="field.fullName"
                :value="field.fullName"
              >
                {{ field.fullName }}
              </SelectItem>
            </SelectContent>
          </Select>
        </div>

        <label v-if="locateMode === 'KEYWORD' || locateMode === 'AUTO'" class="grid gap-1">
          <span class="text-[11px] text-muted-foreground">
            {{
              locateMode === "KEYWORD" ? "盖章关键字（必填，从末页向前匹配）" : "盖章关键字（可选）"
            }}
          </span>
          <input
            v-model="stampKey"
            type="text"
            maxlength="80"
            placeholder="例如：盖章处、甲方签章"
            class="h-8 w-full rounded-sm border border-input bg-card px-2.5 text-[12px] text-foreground outline-none focus-visible:border-ring focus-visible:ring-1 focus-visible:ring-ring"
          />
        </label>

        <div
          v-if="locateMode === 'PLACEMENT' || locateMode === 'AUTO'"
          class="rounded-sm border border-foreground/[0.07] bg-card px-2.5 py-2 text-[11px] text-muted-foreground"
        >
          <template v-if="placement">
            已选画布坐标：第 {{ placement.pageIndex + 1 }} 页 ·
            <span class="tabular-nums">{{ formatSignatureRegion(placement.rect) }}</span>
          </template>
          <template v-else>
            {{
              locateMode === "PLACEMENT"
                ? "请点击左侧预览顶部的「在预览中选择章位」框选矩形或输入坐标。"
                : "未选定画布坐标（如需指定区域，可在左侧预览顶部点击「在预览中选择章位」）。"
            }}
          </template>
        </div>

        <div
          v-if="locateMode !== 'UNSIGNED_FIELD' && !(locateMode === 'PLACEMENT' && placement)"
          class="grid grid-cols-2 gap-2"
        >
          <label class="grid gap-1">
            <span class="text-[11px] text-muted-foreground">印章宽度（pt）</span>
            <input
              v-model.number="stampWidth"
              type="number"
              min="24"
              max="400"
              step="2"
              class="h-8 w-full rounded-sm border border-input bg-card px-2.5 text-[12px] tabular-nums text-foreground outline-none focus-visible:border-ring focus-visible:ring-1 focus-visible:ring-ring"
            />
          </label>
          <label class="grid gap-1">
            <span class="text-[11px] text-muted-foreground">印章高度（pt）</span>
            <input
              v-model.number="stampHeight"
              type="number"
              min="24"
              max="400"
              step="2"
              class="h-8 w-full rounded-sm border border-input bg-card px-2.5 text-[12px] tabular-nums text-foreground outline-none focus-visible:border-ring focus-visible:ring-1 focus-visible:ring-ring"
            />
          </label>
        </div>
      </div>

      <!-- 范围与数字签名选项 -->
      <div class="grid gap-2.5 rounded-md border border-foreground/[0.08] bg-background p-3">
        <label class="flex cursor-pointer items-center gap-2 text-[12px] text-foreground">
          <input v-model="allPage" type="checkbox" class="size-3.5 accent-primary" />
          <span>所有页面都盖章（allPage）</span>
        </label>

        <label class="flex cursor-pointer items-center gap-2 text-[12px] text-foreground">
          <input v-model="attachSignature" type="checkbox" class="size-3.5 accent-primary" />
          <span>附带模拟数字签名（自签名测试证书 CMS）</span>
        </label>

        <div v-if="attachSignature" class="grid gap-2 border-t border-foreground/[0.06] pt-2">
          <label class="grid gap-1">
            <span class="text-[11px] text-muted-foreground">签章人 CN（可选，默认取印章文字）</span>
            <input
              v-model="signerName"
              type="text"
              maxlength="64"
              placeholder="ZPDF Mock Signer"
              class="h-8 w-full rounded-sm border border-input bg-card px-2.5 text-[12px] text-foreground outline-none focus-visible:border-ring focus-visible:ring-1 focus-visible:ring-ring"
            />
          </label>
          <div class="grid grid-cols-2 gap-2">
            <label class="grid gap-1">
              <span class="text-[11px] text-muted-foreground">签章原因（可选）</span>
              <input
                v-model="signReason"
                type="text"
                maxlength="80"
                placeholder="模拟盖章测试"
                class="h-8 w-full rounded-sm border border-input bg-card px-2.5 text-[12px] text-foreground outline-none focus-visible:border-ring focus-visible:ring-1 focus-visible:ring-ring"
              />
            </label>
            <label class="grid gap-1">
              <span class="text-[11px] text-muted-foreground">签章地点（可选）</span>
              <input
                v-model="signLocation"
                type="text"
                maxlength="80"
                placeholder="本地工作台"
                class="h-8 w-full rounded-sm border border-input bg-card px-2.5 text-[12px] text-foreground outline-none focus-visible:border-ring focus-visible:ring-1 focus-visible:ring-ring"
              />
            </label>
          </div>
        </div>
      </div>

      <p v-if="mockStampValidationMessage" class="text-[12px] text-muted-foreground">
        {{ mockStampValidationMessage }}
      </p>

      <div class="flex flex-wrap items-center gap-2">
        <Button
          type="button"
          variant="default"
          size="sm"
          :disabled="!canSubmitMockStamp"
          @click="executeMockStamp"
        >
          <Stamp class="size-3.5" />
          {{ mocking ? "正在模拟盖章…" : "执行模拟盖章" }}
        </Button>
      </div>
    </section>
  </section>
</template>

<style scoped>
.seal-preview-box {
  background-color: var(--card);
  background-image:
    linear-gradient(45deg, rgb(128 128 128 / 0.1) 25%, transparent 25%),
    linear-gradient(-45deg, rgb(128 128 128 / 0.1) 25%, transparent 25%),
    linear-gradient(45deg, transparent 75%, rgb(128 128 128 / 0.1) 75%),
    linear-gradient(-45deg, transparent 75%, rgb(128 128 128 / 0.1) 75%);
  background-size: 12px 12px;
  background-position:
    0 0,
    0 6px,
    6px -6px,
    -6px 0;
}
</style>
