<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from "vue";
import {
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogOverlay,
  AlertDialogPortal,
  AlertDialogRoot,
  AlertDialogTitle,
  AlertDialogTrigger,
} from "reka-ui";
import StatusBadge from "../../components/ui/StatusBadge.vue";
import {
  api,
  documentPath,
  errorText,
  RequestError,
  writeHeaders,
  type Session,
  type SignaturePlacement,
  type SigningAttempt,
  type Version,
} from "./api";

type SignState =
  | "REQUESTED"
  | "DISPATCHING"
  | "PENDING"
  | "UNKNOWN"
  | "VERIFYING"
  | "QUARANTINED"
  | "SUCCEEDED"
  | "FAILED";

interface SignRequest {
  requestId: string;
  inputVersionId: string;
  state: SignState;
  resultVersionId: string | null;
  code: string | null;
  traceId: string;
}

interface Verification {
  state: "VERIFIED" | "SIGNATURE_DETECTED" | "UNSIGNED";
  verifiedAt: string | null;
}

const props = defineProps<{
  documentId: string;
  version: Version;
  session: Session;
  canSign: boolean;
  canReview: boolean;
  enabled: boolean;
  blocked: boolean;
  unsaved: boolean;
  placement?: SignaturePlacement;
  attempt?: SigningAttempt;
}>();

const emit = defineEmits<{
  attempt: [documentId: string, value: SigningAttempt | undefined];
  submitting: [boolean];
  changed: [documentId: string];
  openResult: [versionId: string];
}>();

const labels: Record<SignState, string> = {
  REQUESTED: "已提交 · 等待处理",
  DISPATCHING: "正在向签章平台派发",
  PENDING: "平台已受理 · 等待结果",
  UNKNOWN: "签章结果待核对",
  VERIFYING: "正在验签",
  QUARANTINED: "结果已隔离 · 等待人工复核",
  SUCCEEDED: "验签通过",
  FAILED: "已确认未签章",
};

const details: Partial<Record<string, string>> = {
  SIGN_CONFIRMED_NOT_EXECUTED: "平台已确认未执行本次签章。",
  SIGN_INPUT_UNAVAILABLE: "原始版本不可用，本次签章未派发。",
  SIGN_OUTCOME_UNKNOWN: "请查询原请求，或凭追踪号联系管理员。",
  SIGN_PROVIDER_UNAVAILABLE: "签章平台暂不可用，请稍后查询原请求。",
  SIGN_RESULT_UNAVAILABLE: "暂时无法取得签章结果，请查询原请求。",
  SIGN_REVIEW_REQUIRED: "请凭追踪号联系管理员进行人工核对。",
  SIGN_RESULT_INVALID: "签章结果的 PDF 校验失败。",
  SIGN_RESULT_MISMATCH: "签章结果与冻结版本无法核对。",
  SIGN_RESULT_TOO_LARGE: "签章结果超过文件大小上限。",
  SIGN_VERIFICATION_FAILED: "指定验签服务拒绝了此结果。",
  SIGN_VERIFICATION_PENDING: "验签尚未完成，文档仍处于冻结状态。",
  SIGN_VERIFIER_UNAVAILABLE: "指定验签服务暂不可用，请稍后查询原请求。",
  SIGN_PUBLICATION_PAUSED: "文档写入已暂停，签后版本尚未发布。",
  SIGN_RECHECK_SCHEDULED: "已安排按原请求重新核对。",
  SIGN_REVIEW_CONFLICT: "此请求状态暂不允许该复核操作。",
  SIGNING_DISABLED: "签章服务暂未开放。",
  INVALID_SIGN_PLACEMENT: "章位超出页面边界，或签章平台暂不支持指定章位。",
  IDEMPOTENCY_CONFLICT: "无法确认原请求，请凭追踪号联系管理员。",
  VERSION_CONFLICT: "文档已有新版本，请核对后再提交签章。",
};
const rejectedSubmitCodes = new Set([
  "BAD_REQUEST",
  "DOCUMENT_LOCKED",
  "DOCUMENT_READ_ONLY",
  "FORBIDDEN",
  "IDEMPOTENCY_CONFLICT",
  "INVALID_SIGN_PLACEMENT",
  "NOT_FOUND",
  "SIGNING_DISABLED",
  "UNAUTHENTICATED",
  "VERSION_CONFLICT",
]);

const requests = shallowRef<SignRequest[]>([]);
const loaded = ref(false);
const querying = ref(false);
const submitting = ref(false);
const queryError = ref("");
const submitError = ref("");
const reviewError = ref("");
const reviewMessage = ref("");
const reviewing = ref(false);
const verification = shallowRef<Verification>();
const verifying = ref(false);
const lifetime = new AbortController();
let polling: number | undefined;
let delay = 5_000;

const path = computed(() => documentPath(props.documentId) + "/sign-requests");
const active = computed(() =>
  requests.value.find((item) => item.state !== "SUCCEEDED" && item.state !== "FAILED"),
);
const result = computed(() =>
  requests.value.find(
    (item) =>
      item.state === "SUCCEEDED" &&
      item.resultVersionId &&
      (item.inputVersionId === props.version.versionId ||
        item.resultVersionId === props.version.versionId),
  ),
);
const current = computed(
  () =>
    active.value ??
    result.value ??
    requests.value.find((item) => item.inputVersionId === props.version.versionId),
);
const retryable = computed(
  () => props.attempt?.versionId === props.version.versionId && !active.value,
);
const canSubmit = computed(
  () =>
    loaded.value &&
    !props.blocked &&
    !props.unsaved &&
    !submitting.value &&
    !active.value &&
    (retryable.value || (!queryError.value && !props.attempt && props.canSign && props.enabled)),
);

function errorMessage(failure: unknown) {
  if (failure instanceof RequestError && failure.problem.code) {
    const message = details[failure.problem.code];
    if (message)
      return failure.problem.traceId ? `${message} 追踪号 ${failure.problem.traceId}` : message;
  }
  return errorText(failure);
}

function schedulePoll() {
  window.clearTimeout(polling);
  const request = active.value;
  if (
    !request ||
    request.state === "QUARANTINED" ||
    request.code === "SIGN_REVIEW_REQUIRED" ||
    lifetime.signal.aborted
  )
    return;
  polling = window.setTimeout(() => {
    void query(request.requestId);
  }, delay);
  delay = Math.min(delay * 2, 30_000);
}

function record(result: SignRequest[] | SignRequest) {
  const previous = current.value;
  if (Array.isArray(result)) requests.value = result;
  else
    requests.value = [
      result,
      ...requests.value.filter((item) => item.requestId !== result.requestId),
    ];
  const latest = current.value;
  if (
    latest &&
    (!previous || previous.requestId !== latest.requestId || previous.state !== latest.state)
  ) {
    delay = 5_000;
    emit("changed", props.documentId);
  }
}

async function query(requestId?: string) {
  if (querying.value || submitting.value || reviewing.value) return;
  querying.value = true;
  queryError.value = "";
  window.clearTimeout(polling);
  let canPoll = true;
  try {
    const scopedPath = requestId ? `${path.value}/${encodeURIComponent(requestId)}` : path.value;
    const result = await api<SignRequest | SignRequest[]>(scopedPath, { signal: lifetime.signal });
    if (!lifetime.signal.aborted) {
      record(result);
      loaded.value = true;
    }
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      queryError.value = errorMessage(failure);
      canPoll = !(failure instanceof RequestError && [401, 403, 404].includes(failure.status));
    }
  } finally {
    querying.value = false;
    if (canPoll) schedulePoll();
  }
}

async function submit() {
  if (!canSubmit.value || querying.value) return;
  const attempt = props.attempt ?? {
    key: crypto.randomUUID(),
    versionId: props.version.versionId,
    placement: props.placement,
  };
  const documentId = props.documentId;
  const isRetry = Boolean(props.attempt);
  emit("attempt", documentId, attempt);
  submitting.value = true;
  emit("submitting", true);
  submitError.value = "";
  try {
    const headers = writeHeaders(props.session);
    headers.set("Idempotency-Key", attempt.key);
    const result = await api<SignRequest>(path.value, {
      method: "POST",
      headers,
      body: JSON.stringify({ inputVersionId: attempt.versionId, placement: attempt.placement }),
      signal: lifetime.signal,
    });
    if (!lifetime.signal.aborted) {
      emit("attempt", documentId, undefined);
      record(result);
    }
  } catch (failure) {
    if (lifetime.signal.aborted) return;
    submitError.value = errorMessage(failure);
    if (
      failure instanceof RequestError &&
      failure.problem.code &&
      rejectedSubmitCodes.has(failure.problem.code)
    ) {
      if (
        !isRetry ||
        ["IDEMPOTENCY_CONFLICT", "SIGNING_DISABLED", "VERSION_CONFLICT"].includes(
          failure.problem.code,
        )
      ) {
        emit("attempt", documentId, undefined);
      }
      emit("changed", documentId);
    }
  } finally {
    submitting.value = false;
    emit("submitting", false);
  }

  if (!lifetime.signal.aborted) await query();
}

async function review(event: SubmitEvent) {
  if (!props.canReview || !active.value || reviewing.value) return;
  const form = event.currentTarget as HTMLFormElement;
  const evidenceReference = new FormData(form).get("evidence");
  const requestId = active.value.requestId;
  const action = active.value.state === "QUARANTINED" ? "KEEP_FROZEN" : "RECHECK";
  reviewing.value = true;
  reviewError.value = "";
  reviewMessage.value = "";
  window.clearTimeout(polling);
  try {
    const reviewed = await api<SignRequest>(
      `${path.value}/${encodeURIComponent(requestId)}/review`,
      {
        method: "POST",
        headers: writeHeaders(props.session),
        signal: lifetime.signal,
        body: JSON.stringify({ action, evidenceReference }),
      },
    );
    if (!lifetime.signal.aborted) {
      form.reset();
      record(reviewed);
      reviewMessage.value = action === "RECHECK" ? "已安排原请求重新核对。" : "隔离复核已记录。";
    }
  } catch (failure) {
    if (!lifetime.signal.aborted) reviewError.value = errorMessage(failure);
  } finally {
    reviewing.value = false;
    schedulePoll();
  }
}

async function loadVerification() {
  if (!props.canReview || verifying.value) return;
  verifying.value = true;
  reviewError.value = "";
  try {
    verification.value = await api<Verification>(
      documentPath(props.documentId, props.version.versionId) + "/verification",
      { signal: lifetime.signal },
    );
  } catch (failure) {
    if (!lifetime.signal.aborted) reviewError.value = errorMessage(failure);
  } finally {
    verifying.value = false;
  }
}

onMounted(() => {
  void query();
});
onBeforeUnmount(() => {
  lifetime.abort();
  window.clearTimeout(polling);
  if (submitting.value) emit("submitting", false);
});
</script>

<template>
  <section class="signing-panel" aria-label="签章与验签">
    <p v-if="version.kind === 'SIGNED'">此版本已通过应用的签章验签流程。</p>
    <p v-else-if="version.hasSignature">此文件包含数字签名。导入时仅检测到签名存在。</p>
    <button
      v-if="canReview && version.hasSignature"
      type="button"
      :disabled="verifying"
      @click="loadVerification"
    >
      查看验签记录
    </button>
    <p v-if="verification" role="status">
      {{
        verification.state === "VERIFIED" && verification.verifiedAt
          ? `验签通过于 ${new Date(verification.verifiedAt).toLocaleString()}`
          : "此版本没有应用验签记录。"
      }}
    </p>

    <div class="signing-actions">
      <AlertDialogRoot v-if="canSubmit && !retryable">
        <AlertDialogTrigger as-child>
          <button type="button" class="primary" :disabled="querying">提交签章</button>
        </AlertDialogTrigger>
        <AlertDialogPortal>
          <AlertDialogOverlay class="signing-overlay" />
          <AlertDialogContent class="signing-dialog">
            <AlertDialogTitle>为版本 {{ version.versionNo }} 提交签章？</AlertDialogTitle>
            <AlertDialogDescription>
              {{
                placement ? `章位在第 ${placement.pageIndex + 1} 页。` : "使用平台默认章位。"
              }}提交后会冻结此文档，结果将在验签通过后发布。
            </AlertDialogDescription>
            <div class="signing-actions">
              <AlertDialogCancel as-child><button type="button">取消</button></AlertDialogCancel>
              <AlertDialogAction as-child
                ><button type="button" class="primary" @click="submit">
                  确认提交
                </button></AlertDialogAction
              >
            </div>
          </AlertDialogContent>
        </AlertDialogPortal>
      </AlertDialogRoot>
      <button v-if="canSubmit && retryable" type="button" :disabled="querying" @click="submit">
        用原请求键确认提交
      </button>
      <button type="button" :disabled="querying || submitting" @click="query()">刷新状态</button>
    </div>

    <p v-if="unsaved" class="signing-detail">请先处理当前草稿或保存冲突，再提交签章。</p>
    <p v-else-if="!enabled && !current && !attempt" class="signing-detail">当前未开放签章提交。</p>
    <p
      v-else-if="loaded && !canSign && !current && !attempt && !version.hasSignature"
      class="signing-detail"
    >
      当前版本不可提交签章。
    </p>
    <p v-if="attempt && !active" class="signing-detail">
      原提交尚未确认。请查看提交时的版本，并使用原请求键核对。
    </p>
    <p v-if="submitting" role="status">正在提交签章请求…</p>
    <p v-if="!loaded && querying" role="status">正在读取签章状态…</p>
    <p v-if="queryError" class="signing-error" role="alert">{{ queryError }}</p>
    <p v-if="submitError" class="signing-error" role="alert">{{ submitError }}</p>
    <p v-if="reviewError" class="signing-error" role="alert">{{ reviewError }}</p>
    <p v-if="reviewMessage" role="status">{{ reviewMessage }}</p>

    <div v-if="current" class="signing-result" aria-live="polite">
      <StatusBadge
        :tone="
          current.state === 'SUCCEEDED'
            ? 'ok'
            : current.state === 'UNKNOWN' ||
                current.state === 'QUARANTINED' ||
                current.state === 'FAILED'
              ? 'warn'
              : undefined
        "
      >
        {{ labels[current.state] }}
      </StatusBadge>
      <p v-if="current.code && details[current.code]" class="signing-detail">
        {{ details[current.code] }}
      </p>
      <p class="signing-detail">请求号 {{ current.requestId }}<br />追踪号 {{ current.traceId }}</p>
      <div v-if="current.state === 'SUCCEEDED' && current.resultVersionId" class="signing-actions">
        <button
          v-if="version.versionId !== current.resultVersionId"
          type="button"
          :disabled="blocked"
          @click="emit('openResult', current.resultVersionId)"
        >
          打开签后版本
        </button>
        <a
          class="button"
          :href="`/api/v1${documentPath(documentId, current.resultVersionId)}/content?download=true`"
          >下载签后 PDF</a
        >
      </div>
      <form
        v-if="
          canReview && ['UNKNOWN', 'PENDING', 'VERIFYING', 'QUARANTINED'].includes(current.state)
        "
        class="review-form"
        @submit.prevent="review"
      >
        <label
          >复核工单号
          <input name="evidence" required maxlength="80" pattern="[A-Za-z0-9][A-Za-z0-9_.\-]{0,79}"
        /></label>
        <button type="submit" :disabled="reviewing || querying || submitting">
          {{ current.state === "QUARANTINED" ? "记录隔离复核" : "核对原请求" }}
        </button>
      </form>
    </div>
  </section>
</template>

<style scoped>
.signing-panel {
  display: grid;
  gap: 0.65rem;
}
.signing-panel p {
  margin: 0;
  overflow-wrap: anywhere;
}
.signing-detail {
  color: var(--text-secondary);
  font-size: 0.875rem;
}
.signing-error {
  color: var(--danger);
}
.signing-result {
  display: grid;
  justify-items: start;
  gap: 0.45rem;
}
.review-form {
  display: grid;
  gap: 0.35rem;
}
.review-form input {
  display: block;
  width: 100%;
}
.signing-actions {
  display: flex;
  align-items: center;
  gap: 0.45rem;
  flex-wrap: wrap;
}
.signing-overlay {
  position: fixed;
  inset: 0;
  z-index: 20;
  background: rgb(15 23 42 / 55%);
}
.signing-dialog {
  position: fixed;
  inset: 0;
  z-index: 21;
  width: min(26rem, calc(100% - 2rem));
  height: max-content;
  margin: auto;
  padding: 1.1rem;
  border-radius: 10px;
  background: var(--surface);
}
.signing-dialog h2 {
  margin-block-start: 0;
  font-size: 1.1rem;
}
.signing-dialog .signing-actions {
  justify-content: end;
}
</style>
