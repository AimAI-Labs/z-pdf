<script setup lang="ts">
import { MapPin, ShieldCheck, Stamp } from "@lucide/vue";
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
  type InspectResult,
  type MockStampResult,
  type SignaturePlacement,
  type VerifyResult,
} from "../api";
import { formatSignatureRegion } from "../signatureRegion";
import MockStampForm from "./MockStampForm.vue";
import SignatureVerifyCard from "./SignatureVerifyCard.vue";
import {
  formatRegionPosition,
  getLocateMethodMeta,
  SIGNATURE_KIND_LABELS,
  signatureAppearanceLabel,
} from "./signatureLocateLabels";
import { VERIFICATION_LABELS } from "./verificationLabels";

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
  "locate-signature": [fieldName: string, pageNumber: number];
}>();

const detectedSignatureLocations = computed(() => props.inspected.signatures ?? []);

const signing = ref(false);
const verifying = ref(false);
const mocking = ref(false);
const verification = shallowRef<VerifyResult>();
const lifetime = new AbortController();

const anyActive = computed(
  () => props.blocked || signing.value || verifying.value || mocking.value,
);
const canSubmit = computed(
  () => !anyActive.value && !props.unsaved && props.enabled && props.inspected.capabilities.canSign,
);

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

async function runVerify() {
  if (anyActive.value) return;
  const snapshotKey = props.snapshotKey;
  verifying.value = true;
  try {
    const result = await verifyPdf(props.bytes, props.filename, lifetime.signal, props.cacheKey);
    if (!lifetime.signal.aborted && props.snapshotKey === snapshotKey) {
      verification.value = result;
      const summary = VERIFICATION_LABELS[result.state];
      const text = result.cacheHit ? `${summary.text}（已读取服务端缓存）` : summary.text;
      if (summary.tone === "ok") toast.success(text);
      else if (summary.tone === "warn") toast.warning(text);
      else toast.info(text);
    }
  } catch (failure) {
    if (!lifetime.signal.aborted && props.snapshotKey === snapshotKey) {
      toast.error(errorText(failure));
    }
  } finally {
    verifying.value = false;
  }
}

function handleMockingChange(active: boolean) {
  mocking.value = active;
  emit("submitting", active);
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

    <section
      v-if="inspected.hasSignature && detectedSignatureLocations.length > 0"
      aria-label="签章定位方式"
      class="grid gap-2.5 rounded-md border border-foreground/[0.08] bg-background p-3.5"
    >
      <div class="flex flex-wrap items-center justify-between gap-2">
        <h3 class="text-[13px] font-semibold tracking-[-0.012em] text-foreground">
          签章定位方式
        </h3>
        <span class="text-[11px] tabular-nums text-muted-foreground">
          共 {{ detectedSignatureLocations.length }} 处签名
        </span>
      </div>

      <ul class="grid gap-2">
        <li
          v-for="(sig, index) in detectedSignatureLocations"
          :key="`${sig.fieldName}-${index}`"
          class="grid gap-1.5 rounded-sm border border-foreground/[0.07] bg-card p-2.5 text-[12px]"
        >
          <div class="flex flex-wrap items-center justify-between gap-1.5">
            <span class="font-semibold text-foreground break-all">{{ sig.fieldName }}</span>
            <StatusBadge :tone="getLocateMethodMeta(sig.locateMethod).tone">
              {{ getLocateMethodMeta(sig.locateMethod).label }}
            </StatusBadge>
          </div>

          <div class="flex flex-wrap gap-1.5 text-[11px] text-muted-foreground">
            <span class="rounded-sm border border-foreground/[0.07] bg-background px-1.5 py-0.5">
              {{ SIGNATURE_KIND_LABELS[sig.signatureKind] ?? sig.signatureKind }}
            </span>
            <span class="rounded-sm border border-foreground/[0.07] bg-background px-1.5 py-0.5">
              {{ signatureAppearanceLabel(sig) }}
            </span>
          </div>

          <p class="text-[11px] leading-relaxed text-muted-foreground">
            {{ sig.evidence }}
          </p>

          <p
            v-if="sig.anchorText"
            class="rounded-sm bg-amber-50/70 px-2 py-1 text-[11px] text-amber-900 dark:bg-amber-500/10 dark:text-amber-200"
          >
            覆盖文本：「{{ sig.anchorText }}」
          </p>

          <ul v-if="sig.regions.length > 0" class="grid gap-1.5 pt-0.5">
            <li
              v-for="(region, regionIndex) in sig.regions"
              :key="regionIndex"
              class="grid gap-1 rounded-sm border border-foreground/[0.06] bg-background px-2 py-1.5 text-[11px]"
            >
              <div class="flex flex-wrap items-center justify-between gap-1.5">
                <span class="font-medium tabular-nums text-foreground">
                  {{ formatRegionPosition(region) }}
                </span>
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
              <span class="tabular-nums text-muted-foreground">
                {{ formatSignatureRegion(region.rect) }}
              </span>
            </li>
          </ul>
          <p v-else class="text-[11px] text-muted-foreground">
            无可视化章位区域（不可见签名）。
          </p>
        </li>
      </ul>
    </section>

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

      <Button type="button" variant="outline" size="sm" :disabled="anyActive" @click="runVerify">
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
      <SignatureVerifyCard
        v-if="verification"
        :verification="verification"
        :inspected="inspected"
        @locate-signature="(fieldName, pageNumber) => emit('locate-signature', fieldName, pageNumber)"
      />
    </Transition>

    <hr class="my-1 border-foreground/[0.08]" />

    <MockStampForm
      :snapshot-key="snapshotKey"
      :cache-key="cacheKey"
      :bytes="bytes"
      :filename="filename"
      :inspected="inspected"
      :write-enabled="writeEnabled"
      :can-mock-stamp="canMockStamp"
      :busy="anyActive"
      :unsaved="unsaved"
      :placement="placement"
      :signal="lifetime.signal"
      @mocking="handleMockingChange"
      @mock-stamped="emit('mock-stamped', $event)"
    />
  </section>
</template>
