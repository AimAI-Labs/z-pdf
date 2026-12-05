<script setup lang="ts">
import {
  ChevronRight,
  Download,
  FileText,
  Filter,
  SlidersHorizontal,
  Stamp,
  Upload,
} from "@lucide/vue";
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from "vue";
import { onBeforeRouteLeave } from "vue-router";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogTitle,
} from "@/components/ui/alert-dialog";
import { Button, buttonVariants } from "@/components/ui/button";
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from "@/components/ui/collapsible";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import FieldEditor from "./FieldEditor.vue";
import PdfPreview from "./PdfPreview.vue";
import SigningPanel from "./SigningPanel.vue";
import {
  api,
  documentPath,
  errorText,
  pagePath,
  RequestError,
  type DocumentSummary,
  type FieldValue,
  type FieldView,
  type Health,
  type Page,
  type SignaturePlacement,
  type SigningAttempt,
  type Version,
} from "./api";

const ALL_FILTER = "__all__";

const health = shallowRef<Health>();
const documents = shallowRef<DocumentSummary[]>([]);
const documentCursor = ref<string | null>(null);
const filter = ref("");
const templateCandidateOpen = ref(false);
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

const filterSelectValue = computed(() => filter.value || ALL_FILTER);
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
  target.value = errorText(failure);
}

async function initialize() {
  void api<Health>("/system/health", { signal: lifetime.signal })
    .then((result) => {
      health.value = result;
    })
    .catch(() => {
      /* The document list request reports backend connection failures. */
    });
  await listDocuments();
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

function updateFilter(value: unknown) {
  const next = value === ALL_FILTER || value == null ? "" : String(value);
  if (filter.value === next) return;
  filter.value = next;
  void listDocuments();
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

function chooseVersionById(versionId: unknown) {
  if (typeof versionId !== "string") return;
  const selected = versions.value.find((item) => item.versionId === versionId);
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
  if (busy.value) return;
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
  if (!documentId || !baseVersionId || !fields.value?.editable || !dirty.value || busy.value)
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
      headers: { "Content-Type": "application/json" },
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
  <section class="space-y-4 text-foreground">
    <header class="flex flex-wrap items-center justify-between gap-3">
      <h1 class="text-xl font-semibold tracking-tight text-foreground">PDF 报表工作台</h1>
      <div class="flex flex-wrap items-center gap-2">
        <StatusBadge v-if="health && !health.features.writeEnabled" tone="warn"
          >只读模式</StatusBadge
        >
      </div>
    </header>

    <Transition name="fade-soft">
      <p
        v-if="error"
        class="rounded-lg border border-red-200 bg-red-50 px-3.5 py-2.5 text-sm text-destructive break-words"
        role="alert"
      >
        {{ error }}
      </p>
    </Transition>
    <Transition name="fade-soft">
      <p
        v-if="status"
        class="rounded-lg border border-emerald-200 bg-emerald-50 px-3.5 py-2.5 text-sm text-emerald-800 break-words"
        role="status"
      >
        {{ status }}
      </p>
    </Transition>

    <div class="workspace-grid">
      <aside
        class="min-w-0 rounded-xl border border-border bg-card p-3.5 shadow-xs"
        aria-label="文档列表"
      >
        <div class="flex items-center justify-between gap-2">
          <h2 class="text-sm font-semibold text-foreground">文档</h2>
          <Popover>
            <PopoverTrigger as-child>
              <Button type="button" variant="outline" size="sm" aria-label="筛选文档">
                <Filter class="size-3.5" />
                筛选
                <span v-if="filter" class="size-1.5 rounded-full bg-primary" aria-hidden="true" />
              </Button>
            </PopoverTrigger>
            <PopoverContent align="end" class="w-56">
              <div class="grid gap-2">
                <span class="text-xs font-medium text-muted-foreground">签名状态</span>
                <Select :model-value="filterSelectValue" @update:model-value="updateFilter">
                  <SelectTrigger aria-label="按签名状态筛选">
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    <SelectItem :value="ALL_FILTER">全部文档</SelectItem>
                    <SelectItem value="WITHOUT_SIGNATURE">未检测到签名</SelectItem>
                    <SelectItem value="WITH_SIGNATURE">包含签名</SelectItem>
                  </SelectContent>
                </Select>
              </div>
            </PopoverContent>
          </Popover>
        </div>

        <form
          v-if="health?.features.writeEnabled"
          class="mt-3 grid gap-2.5 border-t border-border/80 pt-3"
          @submit.prevent="submitUpload"
        >
          <label for="report-file" class="text-xs font-medium text-muted-foreground">
            导入 PDF
          </label>
          <input
            id="report-file"
            name="file"
            type="file"
            accept="application/pdf,.pdf"
            required
            :disabled="busy"
            class="w-full text-xs text-muted-foreground file:mr-2 file:rounded-md file:border file:border-input file:bg-card file:px-2 file:py-1 file:text-xs file:font-medium file:text-foreground file:transition-colors file:duration-150 hover:file:bg-accent"
          />

          <Collapsible v-model:open="templateCandidateOpen">
            <CollapsibleTrigger as-child>
              <button
                type="button"
                class="group inline-flex items-center gap-1 rounded text-xs font-medium text-muted-foreground transition-colors duration-150 hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring/60"
              >
                <ChevronRight
                  class="size-3.5 transition-transform duration-200 group-data-[state=open]:rotate-90 motion-reduce:transition-none"
                />
                指定模板候选
              </button>
            </CollapsibleTrigger>
            <CollapsibleContent>
              <div class="mt-2 grid gap-2 rounded-md bg-muted/40 p-2.5">
                <label class="grid gap-1 text-xs text-muted-foreground">
                  模板编号
                  <input
                    name="templateKey"
                    maxlength="80"
                    :disabled="busy"
                    class="h-7.5 w-full rounded-md border border-input bg-card px-2 text-xs text-foreground shadow-2xs transition-[border-color,box-shadow] duration-150 focus:outline-none focus:ring-2 focus:ring-ring/60"
                  />
                </label>
                <label class="grid gap-1 text-xs text-muted-foreground">
                  模板版次
                  <input
                    name="templateRevision"
                    maxlength="80"
                    :disabled="busy"
                    class="h-7.5 w-full rounded-md border border-input bg-card px-2 text-xs text-foreground shadow-2xs transition-[border-color,box-shadow] duration-150 focus:outline-none focus:ring-2 focus:ring-ring/60"
                  />
                </label>
              </div>
            </CollapsibleContent>
          </Collapsible>

          <Button
            type="submit"
            variant="default"
            size="sm"
            class="justify-self-start"
            :disabled="busy"
          >
            <Upload class="size-3.5" />
            导入
          </Button>
        </form>

        <div class="mt-3 border-t border-border/80 pt-3">
          <p
            v-if="listing && !documents.length"
            role="status"
            class="py-4 text-center text-xs text-muted-foreground"
          >
            正在加载文档…
          </p>
          <p v-else-if="!documents.length" class="py-4 text-center text-xs text-muted-foreground">
            暂无文档。
          </p>
          <ul v-else class="document-list space-y-1">
            <li v-for="item in documents" :key="item.documentId">
              <button
                type="button"
                class="group grid w-full gap-0.5 rounded-lg border px-2.5 py-2 text-start transition-[color,background-color,border-color,box-shadow] duration-150 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring/60 disabled:pointer-events-none disabled:opacity-50"
                :class="
                  selectedDocument?.documentId === item.documentId
                    ? 'border-primary/40 bg-accent text-foreground shadow-2xs'
                    : 'border-transparent bg-transparent text-foreground hover:bg-muted/70'
                "
                :aria-current="
                  selectedDocument?.documentId === item.documentId ? 'true' : undefined
                "
                :disabled="busy"
                @click="openSelected(item.documentId)"
              >
                <span class="text-sm font-medium leading-snug break-words">{{ item.name }}</span>
                <small class="text-xs text-muted-foreground">
                  版本 {{ item.currentVersion.versionNo }} · {{ item.currentVersion.pageCount }} 页
                </small>
              </button>
            </li>
          </ul>
          <Button
            v-if="documentCursor"
            type="button"
            variant="outline"
            size="sm"
            class="mt-2 w-full"
            :disabled="listing"
            @click="listDocuments(true)"
          >
            更多文档
          </Button>
        </div>
      </aside>

      <div class="min-w-0 overflow-hidden rounded-xl border border-border bg-card shadow-xs">
        <div
          v-if="selectedDocument && version"
          class="space-y-2.5 border-b border-border bg-card px-4 py-3.5"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <h2 class="text-base font-semibold text-foreground break-words">
              {{ selectedDocument.name }}
            </h2>
            <StatusBadge v-if="version.kind === 'SIGNED'" tone="ok">已验签</StatusBadge>
            <StatusBadge v-else-if="version.hasSignature" tone="warn">检测到签名</StatusBadge>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <div class="flex items-center gap-2">
              <span class="text-xs font-medium text-muted-foreground">版本</span>
              <Select
                :model-value="version.versionId"
                :disabled="busy || !versions.length"
                @update:model-value="chooseVersionById"
              >
                <SelectTrigger class="h-8 w-44 text-xs" aria-label="切换版本">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  <SelectItem
                    v-if="!versions.some((item) => item.versionId === version?.versionId)"
                    :value="version.versionId"
                  >
                    版本 {{ version.versionNo }}
                  </SelectItem>
                  <SelectItem
                    v-for="item in versions"
                    :key="item.versionId"
                    :value="item.versionId"
                  >
                    版本 {{ item.versionNo
                    }}{{ selectedDocument.versionId === item.versionId ? "（当前）" : "（历史）" }}
                  </SelectItem>
                </SelectContent>
              </Select>
            </div>
            <Button
              v-if="versionCursor"
              type="button"
              variant="outline"
              size="sm"
              :disabled="opening || busy"
              @click="loadOlderVersions"
            >
              更早版本
            </Button>
            <a
              :class="buttonVariants({ variant: 'outline', size: 'sm' })"
              :href="contentUrl + '?download=true'"
            >
              <Download class="size-3.5" />
              下载此版本
            </a>
            <small v-if="version.templateKey" class="text-xs text-muted-foreground">
              模板 {{ version.templateKey }} · {{ version.templateRevision }}
            </small>
          </div>
        </div>

        <Transition name="fade-soft">
          <p
            v-if="detailError"
            class="m-3 rounded-lg border border-red-200 bg-red-50 px-3.5 py-2.5 text-sm text-destructive break-words"
            role="alert"
          >
            {{ detailError }}
          </p>
        </Transition>

        <Transition name="fade-soft">
          <section
            v-if="conflictVersion && selectedDocument"
            class="m-3 space-y-2.5 overflow-auto rounded-lg border border-amber-200 bg-amber-50/70 p-3.5"
            aria-label="保存冲突"
          >
            <table v-if="conflict" class="w-full border-collapse text-xs">
              <thead>
                <tr class="border-b border-amber-200 text-amber-950">
                  <th scope="col" class="px-2 py-1.5 text-start font-semibold">字段</th>
                  <th scope="col" class="px-2 py-1.5 text-start font-semibold">原值</th>
                  <th scope="col" class="px-2 py-1.5 text-start font-semibold">当前值</th>
                  <th scope="col" class="px-2 py-1.5 text-start font-semibold">你的草稿</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="item in comparison"
                  :key="item.name"
                  class="border-b border-amber-200/70 align-top"
                >
                  <th scope="row" class="px-2 py-1.5 text-start font-medium">{{ item.name }}</th>
                  <td class="px-2 py-1.5">{{ formatValue(item.old) }}</td>
                  <td class="px-2 py-1.5">{{ formatValue(item.latest) }}</td>
                  <td class="px-2 py-1.5 font-medium">{{ formatValue(item.proposed) }}</td>
                </tr>
              </tbody>
            </table>
            <Button
              type="button"
              variant="outline"
              size="sm"
              :disabled="busy"
              @click="openSelected(selectedDocument.documentId)"
            >
              打开当前版本
            </Button>
          </section>
        </Transition>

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
          <Tabs
            :model-value="tab"
            class="details min-w-0 border-l border-border bg-card"
            @update:model-value="
              (value) => {
                tab = String(value);
              }
            "
          >
            <div class="border-b border-border p-2.5">
              <TabsList aria-label="文档详情">
                <TabsTrigger value="fields">
                  <SlidersHorizontal class="size-3.5" />
                  字段
                </TabsTrigger>
                <TabsTrigger value="signing">
                  <Stamp class="size-3.5" />
                  签章
                </TabsTrigger>
              </TabsList>
            </div>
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
              <p v-else class="py-4 text-center text-xs text-muted-foreground" role="status">
                {{ opening ? "正在读取字段…" : "字段信息不可用。" }}
              </p>
            </TabsContent>
            <TabsContent value="signing" class="detail-panel">
              <SigningPanel
                v-if="tab === 'signing'"
                :key="selectedDocument.documentId"
                :document-id="selectedDocument.documentId"
                :version="version"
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
          </Tabs>
        </div>

        <div
          v-else-if="opening"
          class="flex flex-col items-center justify-center gap-2 py-16 text-sm text-muted-foreground"
          role="status"
        >
          正在打开文档…
        </div>
        <div
          v-else-if="!detailError"
          class="flex flex-col items-center justify-center gap-2.5 py-16 text-center text-sm text-muted-foreground"
        >
          <span
            class="inline-flex size-10 items-center justify-center rounded-full bg-muted text-muted-foreground"
            aria-hidden="true"
          >
            <FileText class="size-5" />
          </span>
          <p class="m-0">选择文档以查看 PDF 和版本。</p>
        </div>
      </div>
    </div>

    <AlertDialog
      :open="Boolean(confirmation)"
      @update:open="
        (open) => {
          if (!open) closeDialog(false);
        }
      "
    >
      <AlertDialogContent
        @close-auto-focus="
          (event) => {
            event.preventDefault();
            returnFocus?.focus();
            returnFocus = null;
          }
        "
      >
        <div class="space-y-1.5">
          <AlertDialogTitle class="text-base font-semibold text-foreground">
            放弃未保存的修改？
          </AlertDialogTitle>
          <AlertDialogDescription class="text-sm text-muted-foreground">
            切换后，当前版本的草稿会清空。
          </AlertDialogDescription>
        </div>
        <div class="flex justify-end gap-2">
          <AlertDialogCancel as-child>
            <Button type="button" variant="outline" size="sm">继续编辑</Button>
          </AlertDialogCancel>
          <Button type="button" variant="destructive" size="sm" @click="closeDialog(true)">
            放弃修改
          </Button>
        </div>
      </AlertDialogContent>
    </AlertDialog>
  </section>
</template>

<style scoped>
.workspace-grid {
  display: grid;
  grid-template-columns: minmax(12rem, 16rem) minmax(0, 1fr);
  gap: 1rem;
  align-items: start;
}
.document-list {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 55vh;
  overflow: auto;
}
.reading-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(16rem, 21rem);
}
.detail-panel {
  padding: 0.75rem;
  max-height: min(70vh, 56rem);
  overflow: auto;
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
  .workspace-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .document-list {
    max-height: 12rem;
  }
}
</style>
