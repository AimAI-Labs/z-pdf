<script setup lang="ts">
import { BarChart3, FileDown, LoaderCircle, ShieldCheck, X } from "@lucide/vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { triggerTextDownload } from "@/lib/download";
import {
  errorText,
  inspectPdfLayers,
  inspectPdfPreflight,
  inspectPdfResources,
  verifyPdf,
  type PdfLayersResult,
  type PdfPreflightResult,
  type PdfResourcesResult,
  type VerifyResult,
} from "../api";
import type { PdfSnapshot } from "../composables/useWorkbenchSnapshot";
import {
  buildDiagnosticHtml,
  buildDiagnosticMarkdown,
  diagnosticSections,
  diagnosticLabels,
  type DiagnosticReportInput,
  type DiagnosticSection,
} from "./diagnosticReport";
import PreflightTab from "./PreflightTab.vue";
import ResourceProfilerTab from "./ResourceProfilerTab.vue";

const props = defineProps<{
  snapshot: PdfSnapshot;
  layers?: PdfLayersResult;
  verification?: VerifyResult;
  layersLoading: boolean;
  subTab: string;
  preflight?: PdfPreflightResult;
  preflightLoading: boolean;
  preflightError: string;
  resources?: PdfResourcesResult;
  resourcesLoading: boolean;
  resourcesError: string;
}>();

const emit = defineEmits<{
  "update:sub-tab": [tab: string];
  "retry-preflight": [];
  "retry-resources": [];
  "open-cos-ref": [objRef: string];
  "locate-field": [fieldName: string];
  "jump-page": [pageNumber: number];
}>();

const currentTab = computed(() => props.subTab || "preflight");
const exportDialogOpen = ref(false);
const reportFormat = ref<"md" | "html">("md");
const fetchMissingSections = ref(true);
const includeOriginalFilename = ref(false);
const exporting = ref(false);

const loadingSections = computed(
  () => props.preflightLoading || props.resourcesLoading || props.layersLoading,
);
const exportWarning = ref("");
let activeExport: AbortController | undefined;
const loaded: Pick<DiagnosticReportInput, DiagnosticSection> = {};

watch(exportDialogOpen, (open) => {
  if (!open) activeExport?.abort();
  exportWarning.value = "";
});
onBeforeUnmount(() => activeExport?.abort());

async function exportDiagnosticReport() {
  const { inspected, key, filename, bytes, cacheKey } = props.snapshot;
  const auto = fetchMissingSections.value;
  if (!inspected || exporting.value || (auto && loadingSections.value)) return;

  const controller = new AbortController();
  const { signal } = controller;
  activeExport = controller;
  exporting.value = true;
  exportWarning.value = "";
  try {
    const failed: DiagnosticSection[] = [];
    let attempted = 0;
    // Fetch serially to leave a parse slot for interactive use.
    async function section<T extends { sha256: string }>(
      name: DiagnosticSection,
      existing: T | undefined,
      fetch: (
        bytes: Uint8Array,
        filename: string,
        signal?: AbortSignal,
        cacheKey?: string,
      ) => Promise<T>,
    ): Promise<T | undefined> {
      signal.throwIfAborted();
      if (existing?.sha256 === inspected?.sha256) return existing;
      if (!auto) return;
      attempted++;
      try {
        const data = await fetch(bytes, filename, signal, cacheKey);
        if (data.sha256 === inspected?.sha256) return data;
      } catch {
        signal.throwIfAborted();
      }
      failed.push(name);
    }

    loaded.preflight = await section(
      "preflight",
      props.preflight ?? loaded.preflight,
      inspectPdfPreflight,
    );
    loaded.resources = await section(
      "resources",
      props.resources ?? loaded.resources,
      inspectPdfResources,
    );
    loaded.layers = await section("layers", props.layers ?? loaded.layers, inspectPdfLayers);
    loaded.verify = await section("verify", props.verification ?? loaded.verify, verifyPdf);
    if (signal.aborted || props.snapshot.key !== key) return;
    const input: DiagnosticReportInput = {
      inspected,
      filename,
      includeOriginalFilename: includeOriginalFilename.value,
      ...loaded,
      failed,
    };
    const missing = diagnosticSections
      .filter((name) => !input[name])
      .map((name) => diagnosticLabels[name]);
    if (attempted && attempted === failed.length) {
      exportWarning.value = `${missing.join("、")}补全失败。请重试，或关闭自动补全，仅导出文档摘要和已有章节。`;
      return;
    }
    const hash12 = inspected.sha256.slice(0, 12) || "report";
    if (reportFormat.value === "html") {
      const html = buildDiagnosticHtml(input);
      triggerTextDownload(html, `zpdf-diagnostic-${hash12}.html`, "text/html;charset=utf-8");
    } else {
      const md = buildDiagnosticMarkdown(input);
      triggerTextDownload(md, `zpdf-diagnostic-${hash12}.md`, "text/markdown;charset=utf-8");
    }
    exportDialogOpen.value = false;
    if (missing.length) toast.warning(`已导出部分报告，缺少${missing.join("、")}。`);
    else toast.success("已导出完整的脱敏排障诊断报告。");
  } catch (failure) {
    if (!signal.aborted) toast.error(errorText(failure));
  } finally {
    activeExport = undefined;
    exporting.value = false;
  }
}
</script>

<template>
  <section class="flex min-h-0 min-w-0 flex-1 flex-col gap-3" aria-label="PDF 底层诊断与审计">
    <div class="flex shrink-0 items-center justify-between gap-2">
      <span class="text-[11px] font-semibold uppercase tracking-[0.05em] text-muted-foreground">
        深度诊断
      </span>
      <Button
        type="button"
        variant="outline"
        size="xs"
        :disabled="!snapshot.inspected || exporting"
        title="导出不含表单值或正文的脱敏排障诊断报告"
        @click="exportDialogOpen = true"
      >
        <FileDown class="size-3" />
        导出报告
      </Button>
    </div>

    <Tabs
      :model-value="currentTab"
      activation-mode="manual"
      :unmount-on-hide="false"
      class="flex min-h-0 min-w-0 flex-1 flex-col gap-3"
      @update:model-value="emit('update:sub-tab', String($event))"
    >
      <TabsList aria-label="诊断视图" class="shrink-0">
        <TabsTrigger value="preflight" class="gap-1 px-2 text-[12px]">
          <ShieldCheck class="size-3.5" />
          预检清单
        </TabsTrigger>
        <TabsTrigger value="resources" class="gap-1 px-2 text-[12px]">
          <BarChart3 class="size-3.5" />
          资源与体积
        </TabsTrigger>
      </TabsList>

      <TabsContent
        value="preflight"
        class="min-h-0 flex-1 overflow-y-auto overscroll-contain pr-0.5 [scrollbar-gutter:stable]"
      >
        <PreflightTab
          :data="preflight"
          :loading="preflightLoading"
          :error="preflightError"
          @retry="emit('retry-preflight')"
          @jump-page="emit('jump-page', $event)"
          @locate-field="emit('locate-field', $event)"
          @open-cos-ref="emit('open-cos-ref', $event)"
        />
      </TabsContent>

      <TabsContent
        value="resources"
        class="min-h-0 flex-1 overflow-y-auto overscroll-contain pr-0.5 [scrollbar-gutter:stable]"
      >
        <ResourceProfilerTab
          :data="resources"
          :loading="resourcesLoading"
          :error="resourcesError"
          @retry="emit('retry-resources')"
          @open-cos-ref="emit('open-cos-ref', $event)"
          @jump-page="emit('jump-page', $event)"
        />
      </TabsContent>
    </Tabs>

    <Dialog v-model:open="exportDialogOpen">
      <DialogContent
        class="flex max-h-[85dvh] max-w-[min(30rem,calc(100%-2rem))] flex-col overflow-hidden p-0"
      >
        <div
          class="flex shrink-0 items-start justify-between gap-3 border-b border-foreground/[0.06] px-6 py-4"
        >
          <div class="flex min-w-0 items-center gap-3">
            <div
              class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-primary/10 text-primary"
            >
              <FileDown class="size-4.5" aria-hidden="true" />
            </div>
            <div class="min-w-0">
              <DialogTitle class="text-[16px] font-semibold tracking-[-0.015em] text-foreground">
                导出脱敏排障诊断报告
              </DialogTitle>
              <DialogDescription class="mt-0.5 text-[12px] leading-relaxed text-muted-foreground">
                仅包含技术结构、预检与算法对照，自动剔除字段值与正文。
              </DialogDescription>
            </div>
          </div>
          <DialogClose as-child>
            <button
              type="button"
              class="flex size-7 shrink-0 items-center justify-center rounded-md text-muted-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-accent hover:text-foreground active:scale-[0.95] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
              aria-label="关闭弹窗"
            >
              <X class="size-4" aria-hidden="true" />
            </button>
          </DialogClose>
        </div>

        <div
          class="min-h-0 flex-1 space-y-4 overflow-y-auto overscroll-contain px-6 py-4 text-[13px] [scrollbar-gutter:stable]"
        >
          <section class="space-y-2">
            <h3 class="text-[11px] font-semibold uppercase tracking-[0.05em] text-muted-foreground">
              报告格式
            </h3>
            <div class="grid grid-cols-2 gap-2.5">
              <button
                type="button"
                class="rounded-[11px] border px-3.5 py-2.5 text-left transition-[color,background-color,border-color,transform] duration-150 ease-out active:scale-[0.97] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
                :class="
                  reportFormat === 'md'
                    ? 'border-primary bg-primary/[0.06] ring-1 ring-primary/25 text-foreground'
                    : 'border-foreground/[0.08] bg-background/70 text-muted-foreground hover:border-foreground/20 hover:text-foreground'
                "
                :disabled="exporting"
                @click="reportFormat = 'md'"
              >
                <span class="block text-[13px] font-semibold text-foreground">Markdown (.md)</span>
                <span class="mt-0.5 block text-[11px] text-muted-foreground"
                  >适合贴入工单或 PR</span
                >
              </button>
              <button
                type="button"
                class="rounded-[11px] border px-3.5 py-2.5 text-left transition-[color,background-color,border-color,transform] duration-150 ease-out active:scale-[0.97] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
                :class="
                  reportFormat === 'html'
                    ? 'border-primary bg-primary/[0.06] ring-1 ring-primary/25 text-foreground'
                    : 'border-foreground/[0.08] bg-background/70 text-muted-foreground hover:border-foreground/20 hover:text-foreground'
                "
                :disabled="exporting"
                @click="reportFormat = 'html'"
              >
                <span class="block text-[13px] font-semibold text-foreground"
                  >独立网页 (.html)</span
                >
                <span class="mt-0.5 block text-[11px] text-muted-foreground">单文件排版归档</span>
              </button>
            </div>
          </section>

          <section class="space-y-2">
            <h3 class="text-[11px] font-semibold uppercase tracking-[0.05em] text-muted-foreground">
              采集与脱敏边界
            </h3>
            <div class="grid gap-2">
              <label
                class="flex cursor-pointer items-start gap-2.5 rounded-[11px] border border-foreground/[0.08] bg-background/70 px-3.5 py-2.5 transition-colors hover:bg-background"
              >
                <input
                  v-model="fetchMissingSections"
                  :disabled="exporting"
                  type="checkbox"
                  class="mt-0.5 size-3.5 shrink-0 accent-primary"
                />
                <span>
                  <span class="block text-[13px] font-semibold text-foreground">
                    自动补全未加载的诊断与验签数据
                  </span>
                  <span class="mt-0.5 block text-[11px] leading-relaxed text-muted-foreground">
                    逐项补全预检、资源审计、修订层与验签结果。关闭后仅导出摘要和已有章节。
                  </span>
                </span>
              </label>

              <label
                class="flex cursor-pointer items-start gap-2.5 rounded-[11px] border border-foreground/[0.08] bg-background/70 px-3.5 py-2.5 transition-colors hover:bg-background"
              >
                <input
                  v-model="includeOriginalFilename"
                  :disabled="exporting"
                  type="checkbox"
                  class="mt-0.5 size-3.5 shrink-0 accent-primary"
                />
                <span>
                  <span class="block text-[13px] font-semibold text-foreground">
                    保留原始文件名
                  </span>
                  <span class="mt-0.5 block text-[11px] leading-relaxed text-muted-foreground">
                    默认关闭，使用 SHA-256 前 12 位作为脱敏文件标识
                  </span>
                </span>
              </label>
            </div>
          </section>
          <p
            v-if="exportWarning && fetchMissingSections"
            role="alert"
            class="text-sm text-destructive"
          >
            {{ exportWarning }}
          </p>
        </div>

        <div
          class="flex shrink-0 items-center justify-end gap-2.5 border-t border-foreground/[0.06] bg-background/50 px-6 py-3.5"
        >
          <Button type="button" variant="outline" size="sm" @click="exportDialogOpen = false">
            取消
          </Button>
          <Button
            type="button"
            variant="default"
            size="sm"
            :disabled="exporting || (fetchMissingSections && loadingSections)"
            @click="exportDiagnosticReport"
          >
            <LoaderCircle v-if="exporting" class="size-3.5 animate-spin" />
            <FileDown v-else class="size-3.5" />
            {{
              exporting
                ? "正在生成…"
                : fetchMissingSections && loadingSections
                  ? "等待分析…"
                  : fetchMissingSections && exportWarning
                    ? "重试并下载"
                    : "生成并下载"
            }}
          </Button>
        </div>
      </DialogContent>
    </Dialog>
  </section>
</template>
