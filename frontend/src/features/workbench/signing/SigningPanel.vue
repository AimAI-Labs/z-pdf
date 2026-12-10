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
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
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

type SigningSubTab = "locate" | "verify" | "mock";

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

const subTab = ref<SigningSubTab>(props.inspected.hasSignature ? "locate" : "mock");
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
    subTab.value = props.inspected.hasSignature ? "locate" : "mock";
  },
);

watch(subTab, (current) => {
  if (
    current === "verify" &&
    props.inspected.hasSignature &&
    !verification.value &&
    !verifying.value &&
    !anyActive.value
  ) {
    void runVerify();
  }
});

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
  <section class="flex min-h-0 min-w-0 flex-1 flex-col gap-3" aria-label="签章与验签">
    <p
      v-if="signedByWorkbench"
      class="shrink-0 rounded-md border border-emerald-600/20 bg-emerald-50/80 px-3.5 py-2.5 text-[13px] leading-relaxed text-emerald-900 dark:border-emerald-400/30 dark:bg-emerald-500/12 dark:text-emerald-200"
    >
      当前 PDF 已在本次会话通过同步签章与验签门禁。
    </p>
    <p
      v-else-if="mockStampedByWorkbench"
      class="shrink-0 rounded-md border border-emerald-600/20 bg-emerald-50/80 px-3.5 py-2.5 text-[13px] leading-relaxed text-emerald-900 dark:border-emerald-400/30 dark:bg-emerald-500/12 dark:text-emerald-200"
    >
      当前 PDF 已完成模拟盖章；可切换至「签名验签」查看签名详情或下载保存。
    </p>
    <p
      v-else-if="inspected.hasSignature"
      class="shrink-0 rounded-md border border-amber-600/25 bg-amber-50/80 px-3.5 py-2.5 text-[13px] leading-relaxed text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-200"
    >
      当前 PDF 包含数字签名，字段已锁定为只读。
    </p>

    <Tabs
      :model-value="subTab"
      activation-mode="manual"
      :unmount-on-hide="false"
      class="flex min-h-0 flex-1 flex-col gap-3"
      @update:model-value="subTab = $event as SigningSubTab"
    >
      <TabsList aria-label="签章功能视图" class="shrink-0">
        <TabsTrigger value="locate" class="gap-1 px-2 text-[12px]">
          <MapPin class="size-3.5" />
          签章定位
          <span
            v-if="detectedSignatureLocations.length > 0"
            class="rounded-full bg-foreground/[0.08] px-1.5 py-0.2 text-[10px] tabular-nums"
          >
            {{ detectedSignatureLocations.length }}
          </span>
        </TabsTrigger>
        <TabsTrigger value="verify" class="gap-1 px-2 text-[12px]">
          <ShieldCheck class="size-3.5" />
          签名验签
        </TabsTrigger>
        <TabsTrigger value="mock" class="gap-1 px-2 text-[12px]">
          <Stamp class="size-3.5" />
          模拟盖章
        </TabsTrigger>
      </TabsList>

      <TabsContent
        value="locate"
        class="min-h-0 flex-1 flex-col gap-3 overflow-y-auto overscroll-contain pr-0.5 [scrollbar-gutter:stable] data-[state=active]:flex"
      >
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
                <span
                  class="rounded-sm border border-foreground/[0.07] bg-background px-1.5 py-0.5"
                >
                  {{ SIGNATURE_KIND_LABELS[sig.signatureKind] ?? sig.signatureKind }}
                </span>
                <span
                  class="rounded-sm border border-foreground/[0.07] bg-background px-1.5 py-0.5"
                >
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

        <div
          v-else
          class="grid gap-2.5 rounded-md border border-dashed border-input bg-background p-4 text-[12px] text-muted-foreground"
        >
          <p class="font-medium text-foreground">当前 PDF 未检测到已签署的数字签名</p>
          <p class="leading-relaxed">
            签章定位方式用于分析已有数字签名的落章方式（预置签名域、关键字锚定、坐标落章、骑缝章、不可见签名等）。你可以先在「模拟盖章」中落章后再查看定位结果。
          </p>
          <div>
            <Button type="button" variant="outline" size="xs" @click="subTab = 'mock'">
              <Stamp class="size-3" />
              前往模拟盖章
            </Button>
          </div>
        </div>
      </TabsContent>

      <TabsContent
        value="verify"
        class="min-h-0 flex-1 flex-col gap-3 overflow-y-auto overscroll-contain pr-0.5 [scrollbar-gutter:stable] data-[state=active]:flex"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <span class="text-[12px] text-muted-foreground">
            {{
              inspected.hasSignature
                ? "校验签名完整性、字节覆盖范围、证书链与专业原始参数。"
                : "当前 PDF 未检测到签名标记，仍可执行一次独立验签确认。"
            }}
          </span>
          <Button
            type="button"
            variant="outline"
            size="sm"
            :disabled="anyActive"
            @click="runVerify"
          >
            <ShieldCheck class="size-3.5" />
            {{ verifying ? "正在检查签名…" : verification ? "重新验签" : "检查签名 / 验签" }}
          </Button>
        </div>

        <Transition name="fade-soft">
          <SignatureVerifyCard
            v-if="verification"
            :verification="verification"
            :inspected="inspected"
            @locate-signature="
              (fieldName, pageNumber) => emit('locate-signature', fieldName, pageNumber)
            "
          />
        </Transition>

        <p
          v-if="!verification && !verifying"
          class="rounded-md border border-dashed border-input px-3 py-6 text-center text-[12px] text-muted-foreground"
        >
          点击上方「检查签名 / 验签」执行本地或外部密码学验签。
        </p>
      </TabsContent>

      <TabsContent
        value="mock"
        class="min-h-0 flex-1 flex-col gap-3.5 overflow-y-auto overscroll-contain pr-0.5 [scrollbar-gutter:stable] data-[state=active]:flex"
      >
        <div
          v-if="enabled"
          class="grid gap-2 rounded-md border border-foreground/[0.08] bg-background p-3"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <span class="text-[12px] font-medium text-foreground">正式签章服务</span>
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
                  <AlertDialogTitle
                    class="text-[17px] font-semibold tracking-[-0.018em] text-foreground"
                  >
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
          </div>
          <p v-if="unsaved" class="text-[11px] text-muted-foreground">
            请先应用或放弃当前字段修改，再执行签章。
          </p>
          <p
            v-else-if="!inspected.capabilities.canSign && !inspected.hasSignature"
            class="text-[11px] text-muted-foreground"
          >
            当前 PDF 格式不支持正式签章。
          </p>
          <p v-if="signing" class="text-[11px] text-muted-foreground" role="status">
            正在调用签章与验签服务…
          </p>
        </div>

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
      </TabsContent>
    </Tabs>
  </section>
</template>
