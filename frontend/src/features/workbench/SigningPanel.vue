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
import {
  errorText,
  signPdf,
  verifyPdf,
  type BinaryPdfResult,
  type InspectResult,
  type SignaturePlacement,
  type VerificationState,
  type VerifyResult,
} from "./api";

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
const signError = ref("");
const verifyError = ref("");
const verification = shallowRef<VerifyResult>();
const lifetime = new AbortController();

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
  SIGNATURE_DETECTED: { text: "检测到数字签名（未配置独立验签器）", tone: "warn" },
  VERIFIED: { text: "验签通过", tone: "ok" },
  REJECTED: { text: "验签未通过", tone: "warn" },
  VERIFIER_UNAVAILABLE: { text: "验签服务暂不可用", tone: "warn" },
};

watch(
  () => props.snapshotKey,
  () => {
    signError.value = "";
    verifyError.value = "";
    verification.value = undefined;
  },
);

async function executeSign() {
  if (!canSubmit.value) return;
  signing.value = true;
  signError.value = "";
  emit("submitting", true);
  try {
    const result = await signPdf(props.bytes, props.filename, props.placement, lifetime.signal);
    if (!lifetime.signal.aborted) {
      emit("signed", result);
    }
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      signError.value = errorText(failure);
    }
  } finally {
    signing.value = false;
    emit("submitting", false);
  }
}

async function runVerify() {
  if (props.blocked || signing.value || verifying.value) return;
  verifying.value = true;
  verifyError.value = "";
  try {
    const result = await verifyPdf(props.bytes, props.filename, lifetime.signal);
    if (!lifetime.signal.aborted) {
      verification.value = result;
    }
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      verifyError.value = errorText(failure);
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
  <section class="grid gap-3" aria-label="签章与验签">
    <p
      v-if="signedByWorkbench"
      class="rounded-lg border border-emerald-200 bg-emerald-50/70 px-3 py-2 text-sm text-emerald-800"
    >
      当前 PDF 已在本次会话通过同步签章与验签门禁。
    </p>
    <p
      v-else-if="inspected.hasSignature"
      class="rounded-lg border border-amber-200 bg-amber-50/70 px-3 py-2 text-sm text-amber-900"
    >
      当前 PDF 包含数字签名，字段已锁定为只读。
    </p>
    <p v-else class="text-xs text-muted-foreground">当前 PDF 未检测到数字签名。</p>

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
          <div class="space-y-1.5">
            <AlertDialogTitle class="text-base font-semibold text-foreground">
              确认对当前 PDF 执行签章？
            </AlertDialogTitle>
            <AlertDialogDescription class="text-sm text-muted-foreground">
              {{
                placement ? `章位在第 ${placement.pageIndex + 1} 页。` : "使用平台默认章位。"
              }}后端将在验签通过后返回已签 PDF，服务端不会留存该文件。
            </AlertDialogDescription>
          </div>
          <div class="flex justify-end gap-2">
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

    <p v-if="unsaved" class="text-xs text-muted-foreground">
      请先应用或放弃当前字段修改，再执行签章。
    </p>
    <p v-else-if="!enabled && !inspected.hasSignature" class="text-xs text-muted-foreground">
      当前环境未开放签章提交。
    </p>
    <p
      v-else-if="!inspected.capabilities.canSign && !inspected.hasSignature"
      class="text-xs text-muted-foreground"
    >
      当前 PDF 格式不支持签章。
    </p>
    <p v-if="signing" class="text-xs text-muted-foreground" role="status">
      正在调用签章与验签服务…
    </p>

    <Transition name="fade-soft">
      <p
        v-if="signError"
        class="rounded-md border border-red-200 bg-red-50 px-3 py-2 text-xs text-destructive break-words"
        role="alert"
      >
        {{ signError }}
      </p>
    </Transition>
    <Transition name="fade-soft">
      <p
        v-if="verifyError"
        class="rounded-md border border-red-200 bg-red-50 px-3 py-2 text-xs text-destructive break-words"
        role="alert"
      >
        {{ verifyError }}
      </p>
    </Transition>

    <Transition name="fade-soft">
      <div
        v-if="verification"
        class="grid justify-items-start gap-2 rounded-lg border border-border bg-muted/35 p-3"
        aria-live="polite"
      >
        <StatusBadge :tone="verificationLabel[verification.state].tone">
          {{ verificationLabel[verification.state].text }}
        </StatusBadge>
        <p class="font-mono text-[11px] leading-relaxed text-muted-foreground break-all">
          检查时间 {{ new Date(verification.checkedAt).toLocaleString() }}<br />
          页数 {{ verification.pageCount }} · SHA-256 {{ verification.sha256.slice(0, 12) }}…
        </p>
      </div>
    </Transition>
  </section>
</template>
