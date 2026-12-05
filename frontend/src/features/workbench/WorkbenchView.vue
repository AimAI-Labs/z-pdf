<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from "vue";
import { onBeforeRouteLeave } from "vue-router";
import {
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogOverlay,
  AlertDialogPortal,
  AlertDialogRoot,
  AlertDialogTitle,
} from "reka-ui";
import {
  TabsContent,
  TabsList,
  TabsRoot,
  TabsTrigger,
} from "@animate-ui/vue/primitives/reka-ui/tabs";
import {
  PopoverContent,
  PopoverPortal,
  PopoverRoot,
  PopoverTrigger,
} from "@animate-ui/vue/primitives/reka-ui/popover";
import StatusBadge from "../../components/ui/StatusBadge.vue";
import FieldEditor from "./FieldEditor.vue";
import PdfPreview from "./PdfPreview.vue";
import SigningPanel from "./SigningPanel.vue";
import {
  api,
  documentPath,
  errorText,
  pagePath,
  RequestError,
  writeHeaders,
  type DocumentSummary,
  type FieldValue,
  type FieldView,
  type Health,
  type Page,
  type Session,
  type SignaturePlacement,
  type SigningAttempt,
  type Version,
} from "./api";

const health = shallowRef<Health>();
const session = shallowRef<Session>();
const documents = shallowRef<DocumentSummary[]>([]);
const documentCursor = ref<string | null>(null);
const filter = ref("");
const selectedDocument = shallowRef<DocumentSummary>();
const version = shallowRef<Version>();
const versions = shallowRef<Version[]>([]);
const versionCursor = ref<string | null>(null);
const fields = shallowRef<FieldView>();
const draft = ref(new Map<string, FieldValue>());
const fieldErrors = ref(new Map<string, string>());
const active = ref<string | null>(null);
const page = ref(1);
const tab = ref("fields");
const busy = ref(false);
const listing = ref(false);
const opening = ref(false);
const status = ref("");
const error = ref("");
const detailError = ref("");
const conflict = shallowRef<FieldView>();
const conflictVersion = ref("");
const confirmation = shallowRef<{ accept: () => void; cancel?: () => void }>();
const signingAttempts = ref(new Map<string, SigningAttempt>());
const signaturePlacement = shallowRef<SignaturePlacement>();
let returnFocus: HTMLElement | null = null;
let listRequest: AbortController | undefined;
let openRequest: AbortController | undefined;
let signingRefresh = 0;
const lifetime = new AbortController();

const markers = computed(
  () =>
    fields.value?.fields.flatMap((field) =>
      field.widgets
        .filter((widget) => widget.pageIndex + 1 === page.value)
        .map((widget) => ({ name: field.fullName, rect: widget.rect })),
    ) ?? [],
);
const dirty = computed(() => draft.value.size > 0);
const signingAttempt = computed(
  () => selectedDocument.value && signingAttempts.value.get(selectedDocument.value.documentId),
);
const supportsPlacement = computed(
  () =>
    selectedDocument.value?.capabilities.canPlaceSignature === true &&
    selectedDocument.value.versionId === version.value?.versionId,
);
const displayedPlacement = computed(() => {
  if (tab.value !== "signing") return undefined;
  const attempt = signingAttempt.value;
  if (attempt?.versionId === version.value?.versionId) return attempt?.placement;
  return supportsPlacement.value ? signaturePlacement.value : undefined;
});
const contentUrl = computed(() =>
  selectedDocument.value && version.value
    ? `/api/v1${documentPath(selectedDocument.value.documentId, version.value.versionId)}/content`
    : "",
);
const comparison = computed(() =>
  [...draft.value].map(([name, value]) => ({
    name,
    proposed: value,
    old: fields.value?.fields.find((field) => field.fullName === name)?.value,
    latest: conflict.value?.fields.find((field) => field.fullName === name)?.value,
  })),
);

function formatValue(value: FieldValue | null | undefined) {
  if (typeof value === "boolean") return value ? "已勾选" : "未勾选";
  return value || (value === "" ? "空白" : "—");
}

function reportFailure(failure: unknown, target = detailError) {
  if (failure instanceof RequestError && failure.status === 401 && session.value) {
    listRequest?.abort();
    openRequest?.abort();
    session.value = undefined;
    selectedDocument.value = undefined;
    version.value = undefined;
    fields.value = undefined;
    documents.value = [];
    versions.value = [];
    draft.value.clear();
    fieldErrors.value.clear();
    conflict.value = undefined;
    conflictVersion.value = "";
    documentCursor.value = null;
    versionCursor.value = null;
    signingAttempts.value.clear();
    signaturePlacement.value = undefined;
    listing.value = false;
    opening.value = false;
    status.value = "";
    error.value = "会话已失效，请重新登录。";
    return;
  }
  target.value = errorText(failure);
}

async function getSession(init: RequestInit = {}) {
  session.value = await api<Session>("/system/session", { ...init, signal: lifetime.signal });
}

async function initialize() {
  void api<Health>("/system/health", { signal: lifetime.signal })
    .then((result) => {
      health.value = result;
    })
    .catch(() => {
      /* The session request reports backend connection failures. */
    });
  try {
    await getSession();
    await listDocuments();
  } catch (failure) {
    if (!lifetime.signal.aborted) {
      if (!(failure instanceof RequestError && failure.status === 401)) {
        error.value = errorText(failure);
      } else if (new URLSearchParams(window.location.search).get("login") === "failed") {
        error.value = "组织账号登录失败，请重试。";
      }
    }
  }
}

async function login(event: SubmitEvent) {
  const form = event.currentTarget as HTMLFormElement;
  const data = new FormData(form);
  const username = String(data.get("username") ?? "");
  const password = String(data.get("password") ?? "");
  if (username.includes(":")) {
    error.value = "用户名不能包含冒号。";
    return;
  }
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  try {
    const bytes = new TextEncoder().encode(`${username}:${password}`);
    const authorization = `Basic ${btoa(String.fromCharCode(...bytes))}`;
    bytes.fill(0);
    await getSession({ headers: { Authorization: authorization } });
    form.reset();
    await listDocuments();
  } catch (failure) {
    if (!lifetime.signal.aborted) error.value = errorText(failure);
  } finally {
    busy.value = false;
  }
}

function logout() {
  askDiscard(() => {
    void endSession();
  });
}

async function endSession() {
  if (!session.value || busy.value) return;
  busy.value = true;
  try {
    const response = await fetch("/api/v1/system/logout", {
      method: "POST",
      headers: writeHeaders(session.value, false),
      credentials: "same-origin",
      signal: lifetime.signal,
    });
    if (!response.ok) throw new Error("Session logout failed");
    window.removeEventListener("beforeunload", beforeUnload);
    window.location.assign("/");
  } catch {
    if (!lifetime.signal.aborted) error.value = "退出失败，请重试。";
  } finally {
    busy.value = false;
  }
}

async function listDocuments(more = false) {
  listRequest?.abort();
  const request = new AbortController();
  listRequest = request;
  listing.value = true;
  if (!more) documentCursor.value = null;
  try {
    const result = await api<Page<DocumentSummary>>(
      pagePath("/documents", more ? documentCursor.value : null, filter.value),
      { signal: request.signal },
    );
    if (request.signal.aborted) return;
    documents.value = more ? [...documents.value, ...result.items] : result.items;
    documentCursor.value = result.nextCursor;
  } catch (failure) {
    if (!request.signal.aborted) reportFailure(failure, error);
  } finally {
    if (!request.signal.aborted) listing.value = false;
  }
}

async function openDocument(documentId: string, chosenVersion?: Version) {
  openRequest?.abort();
  const request = new AbortController();
  openRequest = request;
  opening.value = true;
  detailError.value = "";
  selectedDocument.value = undefined;
  version.value = undefined;
  fields.value = undefined;
  signaturePlacement.value = undefined;
  versions.value = [];
  versionCursor.value = null;
  conflict.value = undefined;
  conflictVersion.value = "";
  draft.value.clear();
  fieldErrors.value.clear();
  page.value = 1;
  tab.value = "fields";
  active.value = null;
  const signal = request.signal;

  try {
    const document = await api<DocumentSummary>(documentPath(documentId), { signal });
    if (signal.aborted) return;
    const selectedVersion = chosenVersion ?? document.currentVersion;
    selectedDocument.value = document;
    version.value = selectedVersion;
    const [history, fieldView] = await Promise.allSettled([
      api<Page<Version>>(documentPath(documentId) + "/versions", { signal }),
      api<FieldView>(documentPath(documentId, selectedVersion.versionId) + "/fields", { signal }),
    ]);
    if (signal.aborted) return;
    if (history.status === "fulfilled") {
      versions.value = history.value.items;
      versionCursor.value = history.value.nextCursor;
    } else {
      reportFailure(history.reason);
    }
    if (signal.aborted) return;
    if (fieldView.status === "fulfilled") {
      if (
        fieldView.value.documentId === documentId &&
        fieldView.value.versionId === selectedVersion.versionId
      ) {
        fields.value = fieldView.value;
      }
    } else {
      reportFailure(fieldView.reason);
    }
  } catch (failure) {
    if (!signal.aborted) reportFailure(failure);
  } finally {
    if (!signal.aborted) opening.value = false;
  }
}

async function loadOlderVersions() {
  const documentId = selectedDocument.value?.documentId;
  const request = openRequest;
  if (!documentId || !versionCursor.value || !request || opening.value) return;
  opening.value = true;
  try {
    const result = await api<Page<Version>>(
      pagePath(documentPath(documentId) + "/versions", versionCursor.value),
      { signal: request.signal },
    );
    if (request.signal.aborted) return;
    versions.value = [...versions.value, ...result.items];
    versionCursor.value = result.nextCursor;
  } catch (failure) {
    if (!request.signal.aborted) reportFailure(failure);
  } finally {
    if (!request.signal.aborted) opening.value = false;
  }
}

function askDiscard(accept: () => void, cancel?: () => void) {
  if (!dirty.value) {
    accept();
    return;
  }
  returnFocus =
    window.document.activeElement instanceof HTMLElement ? window.document.activeElement : null;
  confirmation.value = { accept, cancel };
}

function closeDialog(accept: boolean) {
  const action = confirmation.value;
  confirmation.value = undefined;
  if (accept) action?.accept();
  else action?.cancel?.();
}

function openSelected(documentId: string, selected?: Version) {
  if (busy.value) return;
  if (
    documentId === selectedDocument.value?.documentId &&
    selected?.versionId === version.value?.versionId
  )
    return;
  askDiscard(() => {
    void openDocument(documentId, selected);
  });
}

function rememberSignAttempt(documentId: string, attempt?: SigningAttempt) {
  if (attempt) signingAttempts.value.set(documentId, attempt);
  else signingAttempts.value.delete(documentId);
}

async function refreshSigningState(documentId: string) {
  const request = openRequest;
  const versionId = version.value?.versionId;
  if (!request || !versionId || selectedDocument.value?.documentId !== documentId) return;
  const refresh = ++signingRefresh;
  const signal = request.signal;
  try {
    const document = await api<DocumentSummary>(documentPath(documentId), { signal });
    if (signal.aborted || refresh !== signingRefresh) return;
    selectedDocument.value = document;
    documents.value = documents.value.map((item) =>
      item.documentId === documentId ? document : item,
    );
    if (!versions.value.some((item) => item.versionId === document.versionId)) {
      versions.value = [document.currentVersion, ...versions.value];
    }
    if (dirty.value || conflictVersion.value) return;
    const view = await api<FieldView>(documentPath(documentId, versionId) + "/fields", { signal });
    if (
      !signal.aborted &&
      refresh === signingRefresh &&
      !dirty.value &&
      !conflictVersion.value &&
      view.documentId === documentId &&
      view.versionId === versionId
    ) {
      fields.value = view;
    }
  } catch (failure) {
    if (!signal.aborted && refresh === signingRefresh) reportFailure(failure);
  }
}

async function openSigningResult(resultVersionId: string) {
  const documentId = selectedDocument.value?.documentId;
  if (!documentId || busy.value) return;
  if (!versions.value.some((item) => item.versionId === resultVersionId)) {
    await refreshSigningState(documentId);
  }
  if (selectedDocument.value?.documentId !== documentId) return;
  const result = versions.value.find((item) => item.versionId === resultVersionId);
  if (result) openSelected(documentId, result);
}

function chooseVersion(event: Event) {
  const input = event.target as HTMLSelectElement;
  const current = version.value;
  const selected = versions.value.find((item) => item.versionId === input.value);
  if (current) input.value = current.versionId;
  if (selectedDocument.value && selected) openSelected(selectedDocument.value.documentId, selected);
}

function recordChange(name: string, value: FieldValue) {
  const field = fields.value?.fields.find((current) => current.fullName === name);
  if (!field || field.readOnly) return;
  fieldErrors.value.delete(name);
  if (field.value === value) draft.value.delete(name);
  else draft.value.set(name, value);
}

async function selectField(name: string) {
  active.value = name;
  tab.value = "fields";
  const index = fields.value?.fields.findIndex((field) => field.fullName === name) ?? -1;
  await nextTick();
  if (active.value !== name || index < 0) return;
  const element = document.getElementById(`pdf-field-${index}`);
  element?.scrollIntoView({ block: "nearest", inline: "nearest" });
  element?.focus({ preventScroll: true });
}

function locate(name: string, targetPage: number) {
  active.value = name;
  page.value = targetPage;
}

function submitUpload(event: SubmitEvent) {
  const form = event.currentTarget as HTMLFormElement;
  const data = new FormData(form);
  askDiscard(() => {
    void upload(form, data);
  });
}

async function upload(form: HTMLFormElement, data: FormData) {
  if (busy.value || !session.value) return;
  const file = data.get("file");
  if (!(file instanceof File) || file.size === 0) {
    error.value = "请选择 PDF 文件。";
    return;
  }
  if (file.size > 25 * 1024 * 1024) {
    error.value = "文件超过 25 MiB。";
    return;
  }
  busy.value = true;
  status.value = "";
  error.value = "";
  try {
    const result = await api<DocumentSummary>("/documents", {
      method: "POST",
      body: data,
      headers: writeHeaders(session.value, false),
      signal: lifetime.signal,
    });
    form.reset();
    filter.value = "";
    await Promise.all([listDocuments(), openDocument(result.documentId, result.currentVersion)]);
    status.value = "PDF 已导入。";
  } catch (failure) {
    if (!lifetime.signal.aborted) reportFailure(failure, error);
  } finally {
    busy.value = false;
  }
}

async function save() {
  const documentId = selectedDocument.value?.documentId;
  const baseVersionId = version.value?.versionId;
  if (
    !session.value ||
    !documentId ||
    !baseVersionId ||
    !fields.value?.editable ||
    !dirty.value ||
    busy.value
  )
    return;
  if (draft.value.size > 100) {
    detailError.value = "单次保存最多可修改 100 个字段。";
    return;
  }

  busy.value = true;
  status.value = "";
  detailError.value = "";
  fieldErrors.value.clear();
  conflict.value = undefined;
  conflictVersion.value = "";
  try {
    const saved = await api<Version>(documentPath(documentId) + "/versions", {
      method: "POST",
      headers: writeHeaders(session.value),
      body: JSON.stringify({
        baseVersionId,
        changes: [...draft.value].map(([fullName, value]) => ({ fullName, value })),
      }),
      signal: lifetime.signal,
    });
    await Promise.all([listDocuments(), openDocument(documentId, saved)]);
    status.value = `已保存版本 ${saved.versionNo}。`;
  } catch (failure) {
    if (lifetime.signal.aborted) return;
    reportFailure(failure);
    if (failure instanceof RequestError) {
      for (const item of failure.problem.errors ?? [])
        fieldErrors.value.set(item.fullName, item.code);
      if (failure.problem.code === "VERSION_CONFLICT" && failure.problem.currentVersionId) {
        conflictVersion.value = failure.problem.currentVersionId;
        try {
          conflict.value = await api<FieldView>(
            documentPath(documentId, conflictVersion.value) + "/fields",
            { signal: lifetime.signal },
          );
        } catch {
          // Preserve the draft and allow opening the current version even if comparison is unavailable.
        }
      }
    }
  } finally {
    busy.value = false;
  }
}

function beforeUnload(event: BeforeUnloadEvent) {
  event.preventDefault();
  event.returnValue = "";
}

watch(dirty, (value) => {
  if (value) window.addEventListener("beforeunload", beforeUnload);
  else window.removeEventListener("beforeunload", beforeUnload);
});

onMounted(() => {
  void initialize();
});
onBeforeRouteLeave(() => {
  if (busy.value) return false;
  if (!dirty.value) return true;
  return new Promise<boolean>((resolve) => {
    askDiscard(
      () => resolve(true),
      () => resolve(false),
    );
  });
});
onBeforeUnmount(() => {
  lifetime.abort();
  listRequest?.abort();
  openRequest?.abort();
  window.removeEventListener("beforeunload", beforeUnload);
});
</script>

<template>
  <section class="workbench">
    <header class="workbench-header">
      <h1>PDF 报表工作台</h1>
      <div class="account">
        <StatusBadge v-if="health && !health.features.writeEnabled" tone="warn"
          >只读模式</StatusBadge
        >
        <span v-if="session">{{ session.username }}</span>
        <button v-if="session" type="button" :disabled="busy" @click="logout">退出</button>
      </div>
    </header>
    <p v-if="error" class="notice error" role="alert">{{ error }}</p>
    <p v-if="status" class="notice success" role="status">{{ status }}</p>

    <div v-if="!session && health?.identityMode === 'OIDC'" class="session-form">
      <h2>登录工作台</h2>
      <a class="button" href="/oauth2/authorization/workbench">使用组织账号登录</a>
    </div>
    <div v-else-if="!session && health?.identityMode === 'UNCONFIGURED'" class="session-form">
      <h2>登录暂不可用</h2>
      <p class="muted">工作台尚未配置身份提供方。</p>
    </div>
    <form
      v-else-if="!session && health?.identityMode === 'LOCAL'"
      class="session-form"
      @submit.prevent="login"
    >
      <h2>登录工作台</h2>
      <label
        >用户名 <input name="username" autocomplete="username" maxlength="100" required
      /></label>
      <label
        >密码
        <input
          name="password"
          type="password"
          autocomplete="current-password"
          maxlength="1024"
          required
      /></label>
      <button type="submit" class="primary" :disabled="busy">登录</button>
    </form>
    <p v-else-if="!session && !error" role="status">正在检查登录状态…</p>

    <div v-if="session" class="workspace">
      <aside class="documents" aria-label="文档列表">
        <div class="section-heading">
          <h2>文档</h2>
          <PopoverRoot>
            <PopoverTrigger type="button" aria-label="筛选文档">筛选</PopoverTrigger>
            <PopoverPortal>
              <PopoverContent class="workbench-popover" :side-offset="6">
                <label
                  >签名状态
                  <select v-model="filter" @change="listDocuments()">
                    <option value="">全部文档</option>
                    <option value="WITHOUT_SIGNATURE">未检测到签名</option>
                    <option value="WITH_SIGNATURE">包含签名</option>
                  </select>
                </label>
              </PopoverContent>
            </PopoverPortal>
          </PopoverRoot>
        </div>
        <form v-if="health?.features.writeEnabled" class="upload" @submit.prevent="submitUpload">
          <label for="report-file">导入 PDF</label>
          <input
            id="report-file"
            name="file"
            type="file"
            accept="application/pdf,.pdf"
            required
            :disabled="busy"
          />
          <details class="template-candidate">
            <summary>指定模板候选</summary>
            <label>模板编号 <input name="templateKey" maxlength="80" :disabled="busy" /></label>
            <label
              >模板版次 <input name="templateRevision" maxlength="80" :disabled="busy"
            /></label>
          </details>
          <button type="submit" :disabled="busy">导入</button>
        </form>
        <p v-if="listing && !documents.length" role="status" class="muted">正在加载文档…</p>
        <p v-else-if="!documents.length" class="muted">暂无文档。</p>
        <ul v-else class="document-list">
          <li v-for="item in documents" :key="item.documentId">
            <button
              type="button"
              :class="{ current: selectedDocument?.documentId === item.documentId }"
              :aria-current="selectedDocument?.documentId === item.documentId ? 'true' : undefined"
              :disabled="busy"
              @click="openSelected(item.documentId)"
            >
              <span>{{ item.name }}</span>
              <small
                >版本 {{ item.currentVersion.versionNo }} ·
                {{ item.currentVersion.pageCount }} 页</small
              >
            </button>
          </li>
        </ul>
        <button
          v-if="documentCursor"
          type="button"
          :disabled="listing"
          @click="listDocuments(true)"
        >
          更多文档
        </button>
      </aside>

      <div class="document-workspace">
        <div v-if="selectedDocument && version" class="document-header">
          <div class="section-heading">
            <h2>{{ selectedDocument.name }}</h2>
            <StatusBadge v-if="version.kind === 'SIGNED'" tone="ok">已验签</StatusBadge>
            <StatusBadge v-else-if="version.hasSignature" tone="warn">检测到签名</StatusBadge>
          </div>
          <div class="version-toolbar">
            <label
              >版本
              <select
                :value="version.versionId"
                :disabled="busy || !versions.length"
                @change="chooseVersion"
              >
                <option
                  v-if="!versions.some((item) => item.versionId === version?.versionId)"
                  :value="version.versionId"
                >
                  版本 {{ version.versionNo }}
                </option>
                <option v-for="item in versions" :key="item.versionId" :value="item.versionId">
                  版本 {{ item.versionNo
                  }}{{ selectedDocument.versionId === item.versionId ? "（当前）" : "（历史）" }}
                </option>
              </select>
            </label>
            <button
              v-if="versionCursor"
              type="button"
              :disabled="opening || busy"
              @click="loadOlderVersions"
            >
              更早版本
            </button>
            <a class="button" :href="contentUrl + '?download=true'">下载此版本</a>
            <small v-if="version.templateKey" class="muted"
              >模板 {{ version.templateKey }} · {{ version.templateRevision }}</small
            >
          </div>
        </div>
        <p v-if="detailError" class="notice error" role="alert">{{ detailError }}</p>
        <section
          v-if="conflictVersion && selectedDocument"
          class="notice conflict"
          aria-label="保存冲突"
        >
          <table v-if="conflict">
            <thead>
              <tr>
                <th scope="col">字段</th>
                <th scope="col">原值</th>
                <th scope="col">当前值</th>
                <th scope="col">你的草稿</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in comparison" :key="item.name">
                <th scope="row">{{ item.name }}</th>
                <td>{{ formatValue(item.old) }}</td>
                <td>{{ formatValue(item.latest) }}</td>
                <td>{{ formatValue(item.proposed) }}</td>
              </tr>
            </tbody>
          </table>
          <button type="button" :disabled="busy" @click="openSelected(selectedDocument.documentId)">
            打开当前版本
          </button>
        </section>

        <div v-if="version && selectedDocument" class="reading-layout">
          <PdfPreview
            :key="contentUrl"
            :source="contentUrl"
            :page-number="page"
            :page-count="version.pageCount"
            :markers="markers"
            :active-field="active"
            :placement="displayedPlacement"
            :placement-enabled="
              tab === 'signing' &&
              supportsPlacement &&
              !signingAttempt &&
              !busy &&
              !opening &&
              !dirty &&
              !conflictVersion
            "
            @placement="signaturePlacement = $event"
            @page="page = $event"
            @field="selectField"
          />
          <TabsRoot
            :model-value="tab"
            class="details"
            @update:model-value="
              (value) => {
                tab = String(value);
              }
            "
          >
            <TabsList class="tabs" aria-label="文档详情">
              <TabsTrigger value="fields">字段</TabsTrigger>
              <TabsTrigger value="signing">签章</TabsTrigger>
            </TabsList>
            <TabsContent value="fields" class="detail-panel">
              <FieldEditor
                v-if="fields"
                :view="fields"
                :draft="draft"
                :active="active"
                :errors="fieldErrors"
                :busy="busy"
                @change="recordChange"
                @locate="locate"
                @save="save"
              />
              <p v-else class="muted" role="status">
                {{ opening ? "正在读取字段…" : "字段信息不可用。" }}
              </p>
            </TabsContent>
            <TabsContent value="signing" class="detail-panel">
              <SigningPanel
                v-if="tab === 'signing'"
                :key="selectedDocument.documentId"
                :document-id="selectedDocument.documentId"
                :version="version"
                :session="session"
                :can-sign="
                  selectedDocument.capabilities.canSign &&
                  selectedDocument.versionId === version.versionId
                "
                :can-review="selectedDocument.capabilities.canVerify"
                :enabled="health?.features.signingEnabled === true"
                :blocked="busy || opening"
                :unsaved="dirty || Boolean(conflictVersion)"
                :placement="supportsPlacement ? signaturePlacement : undefined"
                :attempt="signingAttempt"
                @attempt="rememberSignAttempt"
                @submitting="busy = $event"
                @changed="refreshSigningState"
                @open-result="openSigningResult"
              />
            </TabsContent>
          </TabsRoot>
        </div>
        <p v-else-if="opening" class="empty" role="status">正在打开文档…</p>
        <p v-else-if="!detailError" class="empty">选择文档以查看 PDF 和版本。</p>
      </div>
    </div>

    <AlertDialogRoot
      :open="Boolean(confirmation)"
      @update:open="
        (open) => {
          if (!open) closeDialog(false);
        }
      "
    >
      <AlertDialogPortal>
        <AlertDialogOverlay class="workbench-overlay" />
        <AlertDialogContent
          class="workbench-dialog"
          @close-auto-focus="
            (event) => {
              event.preventDefault();
              returnFocus?.focus();
              returnFocus = null;
            }
          "
        >
          <AlertDialogTitle>放弃未保存的修改？</AlertDialogTitle>
          <AlertDialogDescription>切换后，当前版本的草稿会清空。</AlertDialogDescription>
          <div class="dialog-actions">
            <AlertDialogCancel>继续编辑</AlertDialogCancel>
            <button type="button" class="primary" @click="closeDialog(true)">放弃修改</button>
          </div>
        </AlertDialogContent>
      </AlertDialogPortal>
    </AlertDialogRoot>
  </section>
</template>

<style scoped>
.workbench {
  color: var(--text-primary);
}
.workbench-header,
.section-heading,
.account,
.version-toolbar {
  display: flex;
  gap: 0.7rem;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
}
.workbench-header {
  margin-bottom: 1rem;
}
.workbench-header h1 {
  margin: 0;
  font-size: 1.45rem;
  font-weight: 700;
}
.section-heading h2 {
  margin: 0;
  font-size: 1rem;
  overflow-wrap: anywhere;
}
.workspace {
  display: grid;
  grid-template-columns: minmax(11rem, 15rem) minmax(0, 1fr);
  gap: 0.85rem;
  align-items: start;
}
.documents,
.document-workspace,
.session-form {
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--surface);
}
.documents {
  padding: 0.8rem;
  min-width: 0;
}
.upload {
  display: grid;
  gap: 0.4rem;
  padding-block: 0.65rem;
  margin-top: 0.55rem;
  border-top: 1px solid var(--border);
}
.upload input {
  width: 100%;
  font-size: 0.82rem;
}
.upload button {
  justify-self: start;
}
.template-candidate {
  font-size: 0.85rem;
}
.template-candidate label {
  display: block;
  margin-block: 0.3rem;
}
.template-candidate input {
  display: block;
}
.document-list {
  list-style: none;
  margin: 0.6rem 0;
  padding: 0;
  max-height: 55vh;
  overflow: auto;
}
.document-list button {
  display: grid;
  width: 100%;
  text-align: start;
  border-color: transparent;
  overflow-wrap: anywhere;
}
.document-list button.current {
  border-color: var(--accent);
  background: var(--surface-subtle);
}
.document-list small,
.muted {
  color: var(--text-secondary);
}
.document-workspace {
  overflow: hidden;
}
.document-header {
  padding: 0.8rem;
  border-bottom: 1px solid var(--border);
}
.version-toolbar {
  margin-top: 0.6rem;
  justify-content: flex-start;
}
.version-toolbar label {
  display: flex;
  align-items: center;
  gap: 0.3rem;
}
.reading-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(15rem, 20rem);
}
.details {
  border-left: 1px solid var(--border);
  min-width: 0;
}
.tabs {
  display: flex;
  border-bottom: 1px solid var(--border);
}
.tabs button {
  border: 0;
  border-bottom: 2px solid transparent;
  border-radius: 0;
  background: transparent;
}
.tabs button[data-state="active"] {
  border-bottom-color: var(--accent);
  color: var(--accent);
}
.detail-panel {
  padding: 0.7rem;
  max-height: min(70vh, 56rem);
  overflow: auto;
}
.detail-panel p {
  margin: 0.25rem 0;
}
.empty {
  margin: 0;
  padding: 2.5rem 1rem;
  text-align: center;
  color: var(--text-secondary);
}
.notice {
  margin: 0.6rem;
  padding: 0.65rem 0.8rem;
  border: 1px solid var(--border);
  border-radius: 6px;
  overflow-wrap: anywhere;
}
.error {
  color: var(--danger);
  background: #fff7f6;
}
.success {
  color: #166534;
  background: #f0fdf4;
}
.conflict {
  overflow: auto;
}
.conflict table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.875rem;
  margin-bottom: 0.5rem;
}
.conflict th,
.conflict td {
  text-align: start;
  padding: 0.25rem 0.4rem;
  border-bottom: 1px solid var(--border);
  vertical-align: top;
}
.session-form {
  max-width: 25rem;
  padding: 1rem;
  display: grid;
  gap: 0.7rem;
}
.session-form h2 {
  font-size: 1rem;
  margin: 0;
}
.session-form input {
  display: block;
  width: 100%;
}
.session-form button {
  justify-self: start;
}
.workbench-popover {
  z-index: 10;
  padding: 0.7rem;
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 6px;
  box-shadow: 0 3px 12px #0f172a20;
}
.workbench-popover label {
  display: grid;
  gap: 0.35rem;
}
.workbench-overlay {
  position: fixed;
  inset: 0;
  z-index: 20;
  background: rgb(15 23 42 / 55%);
}
.workbench-dialog {
  position: fixed;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  z-index: 21;
  width: min(26rem, calc(100% - 2rem));
  background: var(--surface);
  border-radius: 10px;
  padding: 1.1rem;
}
.workbench-dialog h2 {
  margin-top: 0;
  font-size: 1.1rem;
}
.dialog-actions {
  display: flex;
  justify-content: end;
  gap: 0.5rem;
}
@media (max-width: 1060px) {
  .reading-layout {
    grid-template-columns: minmax(0, 1fr);
  }
  .details {
    border-left: 0;
    border-top: 1px solid var(--border);
  }
}
@media (max-width: 640px) {
  .workspace {
    grid-template-columns: minmax(0, 1fr);
  }
  .document-list {
    max-height: 12rem;
  }
}
</style>
