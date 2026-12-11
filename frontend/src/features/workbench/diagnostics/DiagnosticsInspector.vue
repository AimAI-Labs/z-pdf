<script setup lang="ts">
import { BarChart3, FileDown, LoaderCircle, Network, ShieldCheck } from "@lucide/vue";
import { TabsContent, TabsList, TabsRoot, TabsTrigger } from "reka-ui";
import { computed, ref } from "vue";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogTitle } from "@/components/ui/dialog";
import { toast } from "@/components/ui/toast";
import { triggerTextDownload } from "@/lib/download";
import {
  errorText,
  inspectPdfLayers,
  inspectPdfPreflight,
  inspectPdfResources,
  verifyPdf,
  type PdfCosNodeResult,
  type PdfCosRootResult,
  type PdfLayersResult,
  type PdfPreflightResult,
  type PdfResourcesResult,
  type VerifyResult,
} from "../api";
import type { PdfSnapshot } from "../composables/useWorkbenchSnapshot";
import CosTreeTab from "./CosTreeTab.vue";
import { buildDiagnosticHtml, buildDiagnosticMarkdown } from "./diagnosticReport";
import PreflightTab from "./PreflightTab.vue";
import ResourceProfilerTab from "./ResourceProfilerTab.vue";

const props = defineProps<{
  snapshot: PdfSnapshot;
  layers?: PdfLayersResult;
  subTab: string;
  preflight?: PdfPreflightResult;
  preflightLoading: boolean;
  preflightError: string;
  resources?: PdfResourcesResult;
  resourcesLoading: boolean;
  resourcesError: string;
  cosRoot?: PdfCosRootResult;
  cosRootLoading: boolean;
  cosRootError: string;
  cosNodes: ReadonlyMap<string, PdfCosNodeResult>;
  cosLoadingRefs: ReadonlySet<string>;
  cosErrors: ReadonlyMap<string, string>;
  activeCosTarget: { objNum: number; genNum: number; token: number } | null;
}>();

const emit = defineEmits<{
  "update:sub-tab": [tab: string];
  "retry-preflight": [];
  "retry-resources": [];
  "retry-cos-root": [];
  "load-cos-node": [objNum: number, genNum: number, includeStream: boolean];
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

async function exportDiagnosticReport() {
  const inspected = props.snapshot.inspected;
  if (!inspected || exporting.value) return;
  exporting.value = true;
  try {
    let preflightData = props.preflight;
    let resourcesData = props.resources;
    let layersData = props.layers;
    let verifyData: VerifyResult | undefined;

    if (fetchMissingSections.value) {
      const { bytes, filename, cacheKey } = props.snapshot;
      const tasks: Promise<void>[] = [];
      if (!preflightData) {
        tasks.push(
          inspectPdfPreflight(bytes, filename, undefined, cacheKey).then((res) => {
            preflightData = res;
          }),
        );
      }
      if (!resourcesData) {
        tasks.push(
          inspectPdfResources(bytes, filename, undefined, cacheKey).then((res) => {
            resourcesData = res;
          }),
        );
      }
      if (!layersData) {
        tasks.push(
          inspectPdfLayers(bytes, filename, undefined, cacheKey).then((res) => {
            layersData = res;
          }),
        );
      }
      tasks.push(
        verifyPdf(bytes, filename, undefined, cacheKey).then((res) => {
          verifyData = res;
        }),
      );
      await Promise.allSettled(tasks);
    }

    const input = {
      inspected,
      filename: props.snapshot.filename,
      includeOriginalFilename: includeOriginalFilename.value,
      preflight: preflightData,
      resources: resourcesData,
      layers: layersData,
      verify: verifyData,
    };

    const hash12 = inspected.sha256.slice(0, 12) || "report";
    if (reportFormat.value === "html") {
      const html = buildDiagnosticHtml(input);
      triggerTextDownload(html, `zpdf-diagnostic-${hash12}.html`, "text/html;charset=utf-8");
    } else {
      const md = buildDiagnosticMarkdown(input);
      triggerTextDownload(md, `zpdf-diagnostic-${hash12}.md`, "text/markdown;charset=utf-8");
    }
    exportDialogOpen.value = false;
    toast.success("已导出脱敏排障诊断报告。");
  } catch (failure) {
    toast.error(errorText(failure));
  } finally {
    exporting.value = false;
  }
}
</script>

<template>
  <section class="flex min-h-0 min-w-0 flex-1 flex-col gap-3" aria-label="PDF 底层诊断与审计">
    <div class="flex items-center justify-between gap-2">
      <span class="text-[11px] font-medium text-muted-foreground">
        底层预检 · 资源审计 · COS 对象树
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

    <TabsRoot
      :model-value="currentTab"
      class="flex min-h-0 min-w-0 flex-1 flex-col gap-3"
      @update:model-value="emit('update:sub-tab', String($event))"
    >
      <TabsList
        class="grid w-full grid-cols-3 gap-1 rounded-md border border-foreground/[0.08] bg-background p-1"
      >
        <TabsTrigger
          value="preflight"
          class="inline-flex items-center justify-center gap-1 rounded px-2 py-1 text-[11px] font-medium text-muted-foreground transition-colors data-[state=active]:bg-primary data-[state=active]:text-primary-foreground"
        >
          <ShieldCheck class="size-3" />
          预检清单
        </TabsTrigger>
        <TabsTrigger
          value="resources"
          class="inline-flex items-center justify-center gap-1 rounded px-2 py-1 text-[11px] font-medium text-muted-foreground transition-colors data-[state=active]:bg-primary data-[state=active]:text-primary-foreground"
        >
          <BarChart3 class="size-3" />
          资源与体积
        </TabsTrigger>
        <TabsTrigger
          value="cos"
          class="inline-flex items-center justify-center gap-1 rounded px-2 py-1 text-[11px] font-medium text-muted-foreground transition-colors data-[state=active]:bg-primary data-[state=active]:text-primary-foreground"
        >
          <Network class="size-3" />
          COS 对象树
        </TabsTrigger>
      </TabsList>

      <TabsContent value="preflight" class="min-h-0 flex-1 overflow-y-auto pr-0.5">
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

      <TabsContent value="resources" class="min-h-0 flex-1 overflow-y-auto pr-0.5">
        <ResourceProfilerTab
          :data="resources"
          :loading="resourcesLoading"
          :error="resourcesError"
          @retry="emit('retry-resources')"
          @open-cos-ref="emit('open-cos-ref', $event)"
          @jump-page="emit('jump-page', $event)"
        />
      </TabsContent>

      <TabsContent value="cos" class="min-h-0 flex-1 overflow-y-auto pr-0.5">
        <CosTreeTab
          :root="cosRoot"
          :loading="cosRootLoading"
          :error="cosRootError"
          :nodes="cosNodes"
          :loading-refs="cosLoadingRefs"
          :errors="cosErrors"
          :active-target="activeCosTarget"
          @retry="emit('retry-cos-root')"
          @load-node="(n, g, s) => emit('load-cos-node', n, g, s)"
          @focus-ref="emit('open-cos-ref', $event)"
        />
      </TabsContent>
    </TabsRoot>

    <Dialog v-model:open="exportDialogOpen">
      <DialogContent class="max-w-md">
        <div class="space-y-1">
          <DialogTitle class="text-[15px] font-semibold">导出脱敏排障诊断报告</DialogTitle>
          <DialogDescription class="text-[12px] text-muted-foreground">
            报告仅包含结构、预检清单、修订层、验签算法对照与字体体积审计；自动屏蔽所有表单字段值、XFA
            业务数据、页面正文及标题作者等敏感元信息。
          </DialogDescription>
        </div>

        <div class="grid gap-3 text-[12px]">
          <div class="grid gap-1.5">
            <span class="font-medium text-foreground">报告格式</span>
            <div class="grid grid-cols-2 gap-2">
              <button
                type="button"
                class="rounded-md border px-3 py-2 text-left transition-colors"
                :class="
                  reportFormat === 'md'
                    ? 'border-primary bg-primary/[0.08] font-medium text-foreground'
                    : 'border-foreground/[0.1] bg-background text-muted-foreground'
                "
                @click="reportFormat = 'md'"
              >
                <span class="block">Markdown (.md)</span>
                <span class="block text-[10px] opacity-80">适合贴入工单或 Issue</span>
              </button>
              <button
                type="button"
                class="rounded-md border px-3 py-2 text-left transition-colors"
                :class="
                  reportFormat === 'html'
                    ? 'border-primary bg-primary/[0.08] font-medium text-foreground'
                    : 'border-foreground/[0.1] bg-background text-muted-foreground'
                "
                @click="reportFormat = 'html'"
              >
                <span class="block">自包含网页 (.html)</span>
                <span class="block text-[10px] opacity-80">独立渲染，适合发送归档</span>
              </button>
            </div>
          </div>

          <label
            class="flex cursor-pointer items-start gap-2 rounded-md border border-foreground/[0.08] bg-background px-2.5 py-2"
          >
            <input
              v-model="fetchMissingSections"
              type="checkbox"
              class="mt-0.5 size-3.5 accent-primary"
            />
            <span>
              <span class="block font-medium text-foreground"
                >自动补全尚未加载的诊断与验签数据</span
              >
              <span class="block text-[11px] text-muted-foreground">
                导出前自动补齐预检、资源审计、修订层与签章验签详情
              </span>
            </span>
          </label>

          <label
            class="flex cursor-pointer items-start gap-2 rounded-md border border-foreground/[0.08] bg-background px-2.5 py-2"
          >
            <input
              v-model="includeOriginalFilename"
              type="checkbox"
              class="mt-0.5 size-3.5 accent-primary"
            />
            <span>
              <span class="block font-medium text-foreground">在报告中保留原始文件名</span>
              <span class="block text-[11px] text-muted-foreground">
                默认关闭，以 SHA-256 前 12 位替代原文件名防止泄露业务信息
              </span>
            </span>
          </label>
        </div>

        <div class="flex justify-end gap-2">
          <Button type="button" variant="outline" size="sm" @click="exportDialogOpen = false">
            取消
          </Button>
          <Button
            type="button"
            variant="default"
            size="sm"
            :disabled="exporting"
            @click="exportDiagnosticReport"
          >
            <LoaderCircle v-if="exporting" class="size-3.5 animate-spin" />
            <FileDown v-else class="size-3.5" />
            {{ exporting ? "正在生成…" : "生成并下载" }}
          </Button>
        </div>
      </DialogContent>
    </Dialog>
  </section>
</template>
