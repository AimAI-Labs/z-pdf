<script setup lang="ts">
import { ArrowLeft, Binary, BookOpen, Compass, FileCode2, LayoutGrid, Layers } from "@lucide/vue";
import { ref, watch } from "vue";
import { RouterLink, useRoute, useRouter } from "vue-router";
import AppTopBar from "@/components/shared/AppTopBar.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import ContentStreamLab from "./components/ContentStreamLab.vue";
import FilterAndSignLab from "./components/FilterAndSignLab.vue";
import OperatorReferenceLab from "./components/OperatorReferenceLab.vue";
import StructureLab from "./components/StructureLab.vue";
import TransformLab from "./components/TransformLab.vue";

type LabTabId = "structure" | "content-stream" | "transform" | "filters-sign" | "reference";

const VALID_TABS: readonly LabTabId[] = [
  "structure",
  "content-stream",
  "transform",
  "filters-sign",
  "reference",
];

function normalizeTab(raw: unknown): LabTabId {
  if (typeof raw === "string" && (VALID_TABS as readonly string[]).includes(raw)) {
    return raw as LabTabId;
  }
  return "structure";
}

const route = useRoute();
const router = useRouter();
const activeTab = ref<LabTabId>(normalizeTab(route.query.tab));
const incomingSnippet = ref<{ title: string; code: string; token: number } | undefined>();

watch(
  () => route.query.tab,
  (next) => {
    const normalized = normalizeTab(next);
    if (normalized !== activeTab.value) {
      activeTab.value = normalized;
    }
  },
);

function handleTabChange(val: string | number) {
  const next = normalizeTab(String(val));
  activeTab.value = next;
  void router.replace({ query: { ...route.query, tab: next } });
}

function handleTrySnippet(payload: { title: string; code: string }) {
  incomingSnippet.value = {
    title: payload.title,
    code: payload.code,
    token: Date.now(),
  };
  handleTabChange("content-stream");
}
</script>

<template>
  <div class="flex h-full w-full flex-col bg-background text-foreground">
    <AppTopBar>
      <template #left>
        <Button as-child variant="outline" size="icon" class="shrink-0">
          <RouterLink :to="{ name: 'workbench' }" aria-label="返回工作台" title="返回工作台">
            <ArrowLeft aria-hidden="true" />
          </RouterLink>
        </Button>
        <div class="flex min-w-0 items-center gap-2">
          <h1 class="truncate text-[16px] font-semibold tracking-[-0.018em] text-foreground">
            PDF 流交互实验室
          </h1>
          <StatusBadge class="hidden shrink-0 sm:inline-flex" tone="ok">
            纯前端离线引擎
          </StatusBadge>
        </div>
      </template>

      <template #right>
        <Button as-child variant="outline" size="sm">
          <RouterLink :to="{ name: 'composer' }">
            <LayoutGrid aria-hidden="true" />
            表单拼装器
          </RouterLink>
        </Button>
      </template>
    </AppTopBar>

    <main class="min-h-0 flex-1 overflow-y-auto px-4 py-4 sm:px-6 sm:py-5">
      <div class="mx-auto flex w-full max-w-[1440px] flex-col gap-4">
        <div
          class="flex flex-wrap items-baseline justify-between gap-2 rounded-lg border border-foreground/[0.08] bg-card px-4 py-3"
        >
          <p class="text-[13px] text-muted-foreground">
            通过可单步回放、可实时改写的互动沙盒，直观理解 PDF
            物理字节切片、增量更新、内容流指令机、CTM 矩阵、流压缩过滤与数字签章
            <code class="font-mono text-foreground">/ByteRange</code> 原理。
          </p>
          <span class="shrink-0 text-[12px] text-muted-foreground">
            所有演算均在当前浏览器内存完成，不读写服务端或本地持久化存储
          </span>
        </div>

        <Tabs
          :model-value="activeTab"
          activation-mode="manual"
          :unmount-on-hide="false"
          class="flex flex-col gap-4"
          @update:model-value="handleTabChange"
        >
          <TabsList aria-label="PDF 流知识实验模块" class="w-full overflow-x-auto">
            <TabsTrigger value="structure" class="px-2.5 text-[13px]">
              <Layers class="size-3.5 shrink-0" aria-hidden="true" />
              文件结构与增量修订
            </TabsTrigger>
            <TabsTrigger value="content-stream" class="px-2.5 text-[13px]">
              <FileCode2 class="size-3.5 shrink-0" aria-hidden="true" />
              内容流单步沙盒
            </TabsTrigger>
            <TabsTrigger value="transform" class="px-2.5 text-[13px]">
              <Compass class="size-3.5 shrink-0" aria-hidden="true" />
              坐标系与 CTM 矩阵
            </TabsTrigger>
            <TabsTrigger value="filters-sign" class="px-2.5 text-[13px]">
              <Binary class="size-3.5 shrink-0" aria-hidden="true" />
              过滤压缩与签章 ByteRange
            </TabsTrigger>
            <TabsTrigger value="reference" class="px-2.5 text-[13px]">
              <BookOpen class="size-3.5 shrink-0" aria-hidden="true" />
              操作符与字典速查
            </TabsTrigger>
          </TabsList>

          <TabsContent value="structure">
            <StructureLab />
          </TabsContent>
          <TabsContent value="content-stream">
            <ContentStreamLab :incoming-snippet="incomingSnippet" />
          </TabsContent>
          <TabsContent value="transform">
            <TransformLab />
          </TabsContent>
          <TabsContent value="filters-sign">
            <FilterAndSignLab />
          </TabsContent>
          <TabsContent value="reference">
            <OperatorReferenceLab @try-snippet="handleTrySnippet" />
          </TabsContent>
        </Tabs>
      </div>
    </main>
  </div>
</template>
