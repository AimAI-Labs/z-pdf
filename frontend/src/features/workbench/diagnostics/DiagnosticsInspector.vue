<script setup lang="ts">
import { BarChart3, Network, ShieldCheck } from "@lucide/vue";
import { TabsContent, TabsList, TabsRoot, TabsTrigger } from "reka-ui";
import { computed } from "vue";
import type {
  PdfCosNodeResult,
  PdfCosRootResult,
  PdfPreflightResult,
  PdfResourcesResult,
} from "../api";
import CosTreeTab from "./CosTreeTab.vue";
import PreflightTab from "./PreflightTab.vue";
import ResourceProfilerTab from "./ResourceProfilerTab.vue";

const props = defineProps<{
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
</script>

<template>
  <section class="flex min-h-0 min-w-0 flex-1 flex-col gap-3" aria-label="PDF 底层诊断与审计">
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
  </section>
</template>
