<script setup lang="ts">
import { ArrowLeft, Binary, BookOpen, Compass, FileCode2, LayoutGrid, Layers } from "@lucide/vue";
import { computed, ref, watch } from "vue";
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

const TAB_META: Record<LabTabId, { title: string; subtitle: string }> = {
  structure: {
    title: "文件结构与增量修订",
    subtitle: "观察解析器如何从 %%EOF 倒序寻址，并通过 /Prev 指针串联不可篡改的修订链。",
  },
  "content-stream": {
    title: "内容流单步沙盒",
    subtitle: "逐条执行 PDF 逆波兰矢量绘图指令，实时透视图形状态栈、路径缓冲与 CTM 变换。",
  },
  transform: {
    title: "坐标系与 CTM 变换矩阵",
    subtitle: "对比左下角原点空间、cm 仿射矩阵左乘顺序与三坐标系间的实时双向换算。",
  },
  "filters-sign": {
    title: "过滤压缩与数字签章",
    subtitle: "串联真实流编解码管线，并亲自验证 /ByteRange 挖洞哈希与文档篡改检出。",
  },
  reference: {
    title: "操作符与 COS 字典速查",
    subtitle: "检索常用内容流操作符与字典键语义，点击即可一键载入沙盒实时运行。",
  },
};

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

const currentMeta = computed(() => TAB_META[activeTab.value]);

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
  <div
    class="flex h-dvh w-full flex-col overflow-hidden bg-background text-foreground max-lg:h-auto max-lg:min-h-dvh max-lg:overflow-visible"
  >
    <AppTopBar>
      <template #left>
        <Button as-child variant="outline" size="icon" class="shrink-0">
          <RouterLink :to="{ name: 'workbench' }" aria-label="返回工作台" title="返回工作台">
            <ArrowLeft aria-hidden="true" />
          </RouterLink>
        </Button>
        <div class="flex min-w-0 items-center gap-2.5">
          <span
            class="truncate font-display text-[16px] font-semibold tracking-[-0.018em] text-foreground"
          >
            PDF 流交互实验室
          </span>
          <StatusBadge class="hidden shrink-0 sm:inline-flex" tone="ok">
            纯前端离线引擎
          </StatusBadge>
        </div>
      </template>

      <template #right>
        <Button as-child variant="outline" size="sm" class="max-sm:w-11 max-sm:px-0">
          <RouterLink :to="{ name: 'composer' }" aria-label="表单拼装器">
            <LayoutGrid aria-hidden="true" />
            <span class="max-sm:hidden">表单拼装器</span>
          </RouterLink>
        </Button>
      </template>
    </AppTopBar>

    <Tabs
      :model-value="activeTab"
      activation-mode="manual"
      :unmount-on-hide="false"
      class="flex min-h-0 flex-1 flex-col overflow-hidden max-lg:overflow-visible"
      @update:model-value="handleTabChange"
    >
      <!-- 吸顶磨砂副导航（Apple sub-nav-frosted） -->
      <div
        class="apple-frosted shrink-0 border-b border-foreground/[0.08] px-3 py-1.5 sm:px-4 max-lg:sticky max-lg:top-0 max-lg:z-20"
      >
        <div class="mx-auto flex w-full max-w-[1600px] items-center justify-between gap-3">
          <div class="min-w-0 flex-1 overflow-x-auto">
            <TabsList
              aria-label="PDF 流知识实验模块"
              class="w-full lg:w-auto max-lg:[&>button]:min-h-11 max-lg:[&>button]:gap-1 max-lg:[&>button]:px-0.5 max-sm:[&>button]:flex-col"
            >
              <TabsTrigger value="structure" class="px-2.5 py-1 text-[12px]">
                <Layers class="size-3.5 shrink-0" aria-hidden="true" />
                <span class="max-lg:sr-only">文件结构与增量修订</span>
                <span aria-hidden="true" class="lg:hidden">结构</span>
              </TabsTrigger>
              <TabsTrigger value="content-stream" class="px-2.5 py-1 text-[12px]">
                <FileCode2 class="size-3.5 shrink-0" aria-hidden="true" />
                <span class="max-lg:sr-only">内容流单步沙盒</span>
                <span aria-hidden="true" class="lg:hidden">内容流</span>
              </TabsTrigger>
              <TabsTrigger value="transform" class="px-2.5 py-1 text-[12px]">
                <Compass class="size-3.5 shrink-0" aria-hidden="true" />
                <span class="max-lg:sr-only">坐标系与 CTM 矩阵</span>
                <span aria-hidden="true" class="lg:hidden">坐标</span>
              </TabsTrigger>
              <TabsTrigger value="filters-sign" class="px-2.5 py-1 text-[12px]">
                <Binary class="size-3.5 shrink-0" aria-hidden="true" />
                <span class="max-lg:sr-only">过滤压缩与签章 ByteRange</span>
                <span aria-hidden="true" class="lg:hidden">签章</span>
              </TabsTrigger>
              <TabsTrigger value="reference" class="px-2.5 py-1 text-[12px]">
                <BookOpen class="size-3.5 shrink-0" aria-hidden="true" />
                <span class="max-lg:sr-only">操作符与字典速查</span>
                <span aria-hidden="true" class="lg:hidden">速查</span>
              </TabsTrigger>
            </TabsList>
          </div>
          <p
            class="hidden max-w-md truncate text-[12px] text-muted-foreground 2xl:block"
            :title="currentMeta.subtitle"
          >
            {{ currentMeta.subtitle }}
          </p>
        </div>
      </div>

      <main
        class="flex min-h-0 flex-1 flex-col overflow-hidden px-3 py-2.5 sm:px-4 sm:py-3 max-lg:overflow-visible"
      >
        <div class="mx-auto flex min-h-0 w-full max-w-[1600px] flex-1 flex-col">
          <h1 class="sr-only">{{ currentMeta.title }}</h1>

          <TabsContent
            value="structure"
            class="min-h-0 flex-1 flex-col data-[state=active]:flex max-lg:[&_.grid>*]:min-w-0"
          >
            <StructureLab />
          </TabsContent>
          <TabsContent
            value="content-stream"
            class="min-h-0 flex-1 flex-col data-[state=active]:flex"
          >
            <ContentStreamLab :incoming-snippet="incomingSnippet" />
          </TabsContent>
          <TabsContent value="transform" class="min-h-0 flex-1 flex-col data-[state=active]:flex">
            <TransformLab />
          </TabsContent>
          <TabsContent
            value="filters-sign"
            class="min-h-0 flex-1 flex-col data-[state=active]:flex max-lg:[&_.grid>*]:min-w-0 max-lg:[&_input]:min-w-0"
          >
            <FilterAndSignLab />
          </TabsContent>
          <TabsContent value="reference" class="min-h-0 flex-1 flex-col data-[state=active]:flex">
            <OperatorReferenceLab @try-snippet="handleTrySnippet" />
          </TabsContent>
        </div>
      </main>
    </Tabs>
  </div>
</template>
