<script setup lang="ts">
import {
  AlertTriangle,
  BookOpen,
  ChevronLeft,
  ChevronRight,
  Code2,
  Layers,
  Network,
  RefreshCw,
} from "@lucide/vue";
import { computed, nextTick, ref, useTemplateRef, watch } from "vue";
import { RouterLink } from "vue-router";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import type { PdfRawStreamResult, PdfStreamResult, StreamEvent, StreamHighlight } from "../api";
import {
  findKeywordMatches,
  findSplitKeywordPages,
  hasEdgeWhitespace,
  splitHighlightSegments,
  streamEventKey,
} from "../streamSearch";
import StreamEventCard, { type DisplayStreamEventItem } from "./StreamEventCard.vue";
import StreamKeywordSearch from "./StreamKeywordSearch.vue";
import StreamRawTab from "./StreamRawTab.vue";
import { STREAM_EVENT_LABELS } from "./streamLabels";

type EventFilter = "ALL" | StreamEvent["type"];
type EventScope = "PAGE" | "MATCHES";
const EVENTS_PER_PAGE = 50;

const props = defineProps<{
  dynamicXfa: boolean;
  stream?: PdfStreamResult;
  loading: boolean;
  error: string;
  rawStream?: PdfRawStreamResult;
  rawLoading: boolean;
  rawError: string;
  filename: string;
  pageNumber: number;
  selectedKey: string | null;
  hoveredKey?: string | null;
  revealToken?: number;
  keyword: string;
  active: boolean;
  rawCosTarget?: { objRef: string; token: number } | null;
}>();

const emit = defineEmits<{
  retry: [];
  "retry-raw": [];
  "request-raw": [];
  select: [payload: StreamHighlight & { eventIndex: number }];
  hover: [payload: (StreamHighlight & { eventIndex: number }) | undefined];
  "jump-page": [pageNumber: number];
  "update:keyword": [value: string];
  "open-cos-ref": [objRef: string];
}>();

const eventList = useTemplateRef<HTMLOListElement>("eventList");

const subTab = defineModel<string>("subTab", { required: true });
const typeFilter = ref<EventFilter>("ALL");
const scope = ref<EventScope>("PAGE");
const activeMatchCursor = ref(0);
const eventPage = ref(1);
const expandedKey = ref<string | null>(null);
const showEventAnnotated = ref(false);
const showEventFormatted = ref(false);

const streamReady = computed(
  () => !props.dynamicXfa && !props.loading && !props.error && !!props.stream,
);
const pages = computed(() => props.stream?.pages ?? []);
const currentPage = computed(() =>
  pages.value.find((item) => item.pageNumber === props.pageNumber),
);
const matches = computed(() => findKeywordMatches(pages.value, props.keyword));
const splitPages = computed(() =>
  findSplitKeywordPages(pages.value, props.keyword, matches.value.length > 0),
);

watch(
  () => [props.keyword, props.stream?.sha256] as const,
  () => {
    activeMatchCursor.value = 0;
    expandedKey.value = null;
    if (!props.keyword && scope.value === "MATCHES") {
      scope.value = "PAGE";
    }
  },
);

watch(
  () => matches.value.length,
  (count) => {
    if (count === 0) {
      activeMatchCursor.value = 0;
      if (scope.value === "MATCHES") scope.value = "PAGE";
    } else if (activeMatchCursor.value >= count) {
      activeMatchCursor.value = 0;
    }
  },
);

interface EventItem {
  key: string;
  pageNumber: number;
  event: StreamEvent;
}

function rectMetrics(rect: readonly [number, number, number, number]) {
  const [x1, y1, x2, y2] = rect;
  return {
    x: x1,
    y: y1,
    width: Math.max(0, x2 - x1),
    height: Math.max(0, y2 - y1),
  };
}

function toDisplayItem(item: EventItem, keyword: string): DisplayStreamEventItem {
  const { event } = item;
  const text = event.type === "TEXT" ? event.text : "";
  return {
    ...item,
    matched: Boolean(keyword) && event.type === "TEXT" && text.includes(keyword),
    segments: event.type === "TEXT" ? splitHighlightSegments(text, keyword) : [],
    edgeWhitespace: event.type === "TEXT" ? hasEdgeWhitespace(text) : false,
    metrics: event.rect ? rectMetrics(event.rect) : null,
  };
}

const showMatches = computed(() => scope.value === "MATCHES" && matches.value.length > 0);
const filteredEvents = computed<EventItem[]>(() => {
  const filter = typeFilter.value;
  if (showMatches.value) {
    return filter === "ALL" || filter === "TEXT" ? matches.value : [];
  }

  const page = currentPage.value;
  if (!page) return [];
  const list: EventItem[] = [];
  for (const event of page.events) {
    if (filter !== "ALL" && event.type !== filter) continue;
    list.push({
      key: streamEventKey(page.pageNumber, event.index),
      pageNumber: page.pageNumber,
      event,
    });
  }
  return list;
});

const eventPageCount = computed(() =>
  Math.max(1, Math.ceil(filteredEvents.value.length / EVENTS_PER_PAGE)),
);
const displayedEvents = computed(() => {
  const start = (eventPage.value - 1) * EVENTS_PER_PAGE;
  const keyword = props.keyword;
  return filteredEvents.value
    .slice(start, start + EVENTS_PER_PAGE)
    .map((item) => toDisplayItem(item, keyword));
});

watch(
  [
    () => props.stream,
    () => (showMatches.value ? undefined : props.pageNumber),
    () => props.keyword,
    typeFilter,
    scope,
  ],
  () => {
    eventPage.value = 1;
  },
);

watch(
  [filteredEvents, eventPage],
  () => {
    if (eventList.value) eventList.value.scrollTop = 0;
  },
  { flush: "post" },
);

const eventFilters = computed(() => {
  const counts = new Map<StreamEvent["type"], number>();
  for (const event of currentPage.value?.events ?? []) {
    counts.set(event.type, (counts.get(event.type) ?? 0) + 1);
  }
  return (Object.keys(STREAM_EVENT_LABELS) as StreamEvent["type"][])
    .filter((type) => counts.has(type) || type === typeFilter.value)
    .map((type) => ({ type, label: STREAM_EVENT_LABELS[type], count: counts.get(type) ?? 0 }));
});

function selectEvent(pageNumber: number, event: StreamEvent) {
  if (!event.rect) return;
  emit("select", {
    pageNumber,
    eventIndex: event.index,
    rect: event.rect,
    kind: event.type,
  });
}

function hoverEvent(pageNumber: number, event: StreamEvent) {
  if (!event.rect) {
    emit("hover", undefined);
    return;
  }
  emit("hover", {
    pageNumber,
    eventIndex: event.index,
    rect: event.rect,
    kind: event.type,
  });
}

function handleCardClick(item: DisplayStreamEventItem) {
  selectEvent(item.pageNumber, item.event);
  if (item.event.rawContent) {
    expandedKey.value = expandedKey.value === item.key ? null : item.key;
  }
}

async function revealEvent(targetKey: string, focusCard = false) {
  const stream = props.stream;
  subTab.value = "events";
  if (scope.value === "MATCHES" && !matches.value.some((match) => match.key === targetKey)) {
    scope.value = "PAGE";
  }
  if (typeFilter.value !== "ALL") {
    const targetEvent = currentPage.value?.events.find(
      (event) => streamEventKey(props.pageNumber, event.index) === targetKey,
    );
    if (targetEvent && targetEvent.type !== typeFilter.value) {
      typeFilter.value = "ALL";
    }
  }

  await nextTick();
  if (props.stream !== stream || props.selectedKey !== targetKey) return;
  const index = filteredEvents.value.findIndex((item) => item.key === targetKey);
  if (index < 0) return;
  eventPage.value = Math.floor(index / EVENTS_PER_PAGE) + 1;

  await nextTick();
  if (props.stream !== stream || props.selectedKey !== targetKey) return;
  const targetEl = eventList.value?.querySelector<HTMLElement>(
    `[data-stream-key="${CSS.escape(targetKey)}"]`,
  );
  if (focusCard) targetEl?.focus({ preventScroll: true });
  targetEl?.scrollIntoView({ block: "nearest", inline: "nearest" });
}

watch(
  () => props.revealToken,
  (token) => {
    if (token && props.selectedKey) void revealEvent(props.selectedKey, true);
  },
);

watch([subTab, typeFilter, scope, eventPage], () => {
  emit("hover", undefined);
  expandedKey.value = null;
});

watch(
  [subTab, () => props.active, streamReady],
  ([currentSubTab, isActive, ready]) => {
    if (isActive && ready && currentSubTab === "raw" && !props.rawStream && !props.rawLoading) {
      emit("request-raw");
    }
  },
  { immediate: true },
);

watch(
  () => [props.active, props.stream?.sha256] as const,
  () => {
    expandedKey.value = null;
  },
);

watch(
  () => props.pageNumber,
  () => {
    const key = expandedKey.value;
    if (!key) return;
    const page = pages.value.find((item) => item.pageNumber === props.pageNumber);
    if (!page?.events.some((event) => streamEventKey(page.pageNumber, event.index) === key)) {
      expandedKey.value = null;
    }
  },
);

watch(
  () => props.selectedKey,
  (key) => {
    if (expandedKey.value && key !== expandedKey.value) {
      expandedKey.value = null;
    }
  },
);

async function jumpToMatch(index: number) {
  const count = matches.value.length;
  if (count === 0) return;
  const normalized = ((index % count) + count) % count;
  activeMatchCursor.value = normalized;
  const target = matches.value[normalized];
  if (!target) return;
  selectEvent(target.pageNumber, target.event);
  await nextTick();
  if (props.selectedKey === target.key) await revealEvent(target.key);
}
</script>

<template>
  <div class="@container flex min-h-0 min-w-0 flex-1 flex-col">
    <Tabs
      :model-value="subTab"
      activation-mode="manual"
      :unmount-on-hide="false"
      class="flex min-h-0 min-w-0 flex-1 flex-col gap-2.5"
      @update:model-value="subTab = String($event)"
    >
      <div class="flex shrink-0 items-center justify-between gap-2">
        <TabsList aria-label="数据流视图" class="min-w-0 flex-1 overflow-x-auto">
          <TabsTrigger value="events" class="px-1.5 text-[12px]">
            <Layers class="hidden size-3.5 shrink-0 @min-[22rem]:block" />
            页面对象
          </TabsTrigger>
          <TabsTrigger value="raw" class="px-1.5 text-[12px]">
            <Code2 class="hidden size-3.5 shrink-0 @min-[22rem]:block" />
            <span class="@min-[25rem]:hidden">原始流</span>
            <span class="@max-[25rem]:hidden">原始 Content Stream</span>
          </TabsTrigger>
          <TabsTrigger value="cos" class="px-1.5 text-[12px]">
            <Network class="hidden size-3.5 shrink-0 @min-[22rem]:block" />
            <span>COS<span class="@min-[25rem]:inline hidden"> 对象树</span></span>
          </TabsTrigger>
        </TabsList>
        <Button as-child variant="outline" size="xs" class="shrink-0">
          <RouterLink
            :to="{ name: 'stream-lab', query: { tab: 'content-stream' } }"
            title="打开 PDF 流原理交互实验室对照学习"
          >
            <BookOpen class="size-3" aria-hidden="true" />
            流实验室
          </RouterLink>
        </Button>
      </div>

      <template v-if="subTab !== 'cos'">
        <InfoNotice
          v-if="dynamicXfa"
          tone="info"
          title="动态 XFA 页面"
          description="页面由表单模板和数据生成，此视图仅适用于标准 PDF 页面内容流。"
        />
        <p
          v-else-if="loading"
          class="rounded-md border border-foreground/[0.08] bg-background px-3 py-6 text-center text-[12px] text-muted-foreground"
          role="status"
        >
          正在解析整份 PDF 数据流…
        </p>

        <div
          v-else-if="error"
          class="space-y-2 rounded-md border border-destructive/25 bg-destructive/[0.05] px-3 py-3 text-[12px] text-destructive"
          role="alert"
        >
          <p>{{ error }}</p>
          <Button type="button" variant="outline" size="xs" @click="emit('retry')">
            <RefreshCw class="size-3" />
            重试解析
          </Button>
        </div>

        <template v-else-if="stream">
          <div
            v-if="stream.eventsTruncated"
            class="flex shrink-0 items-start gap-2 rounded-md border border-amber-600/25 bg-amber-50/85 px-3 py-2 text-[12px] text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/10 dark:text-amber-100"
            role="status"
          >
            <AlertTriangle class="mt-0.5 size-3.5 shrink-0 text-amber-700 dark:text-amber-300" />
            <span>
              页面对象数量或路径段数超过单文档上限。已返回
              {{ stream.totalEvents.toLocaleString() }} 条对象记录，部分数据已截断。
            </span>
          </div>

          <StreamKeywordSearch
            :keyword="keyword"
            :matches="matches"
            :split-pages="splitPages"
            :active-match-cursor="activeMatchCursor"
            @update:keyword="emit('update:keyword', $event)"
            @jump-match="jumpToMatch"
            @jump-page="emit('jump-page', $event)"
          />
        </template>
      </template>
      <TabsContent value="events" class="min-h-0 flex-1 flex-col gap-2.5 data-[state=active]:flex">
        <template v-if="streamReady">
          <p class="shrink-0 text-[11px] text-muted-foreground">
            点击卡片可定位到 PDF，点击预览中的对象可定位到卡片。
          </p>
          <div class="flex shrink-0 flex-wrap items-center justify-between gap-1.5">
            <div class="flex flex-wrap items-center gap-1" role="group" aria-label="对象类型筛选">
              <Button
                type="button"
                size="xs"
                class="rounded-sm"
                :variant="typeFilter === 'ALL' ? 'default' : 'outline'"
                :aria-pressed="typeFilter === 'ALL'"
                @click="typeFilter = 'ALL'"
              >
                全部
              </Button>
              <Button
                v-for="filter in eventFilters"
                :key="filter.type"
                type="button"
                size="xs"
                class="rounded-sm"
                :variant="typeFilter === filter.type ? 'default' : 'outline'"
                :aria-pressed="typeFilter === filter.type"
                @click="typeFilter = filter.type"
              >
                {{ filter.label }} {{ filter.count }}
              </Button>
            </div>

            <div
              v-if="keyword && matches.length > 0"
              class="inline-flex items-center gap-1"
              role="group"
              aria-label="显示范围"
            >
              <Button
                type="button"
                size="xs"
                :variant="scope === 'PAGE' ? 'secondary' : 'ghost'"
                @click="scope = 'PAGE'"
              >
                第 {{ pageNumber }} 页
              </Button>
              <Button
                type="button"
                size="xs"
                :variant="scope === 'MATCHES' ? 'secondary' : 'ghost'"
                @click="scope = 'MATCHES'"
              >
                全部命中 ({{ matches.length }})
              </Button>
            </div>
          </div>

          <div class="flex shrink-0 flex-wrap items-center justify-between gap-1.5">
            <p class="text-[11px] tabular-nums text-muted-foreground">
              <template v-if="showMatches">跨页命中 {{ filteredEvents.length }} 条</template>
              <template v-else>
                第 {{ pageNumber }} 页 · 共 {{ currentPage?.events.length ?? 0 }} 条
                <template v-if="typeFilter !== 'ALL'">
                  · 筛选后 {{ filteredEvents.length }} 条
                </template>
              </template>
              · 当前显示 {{ displayedEvents.length }} 条
            </p>

            <nav
              v-if="eventPageCount > 1"
              class="inline-flex items-center gap-1 text-[11px] tabular-nums text-muted-foreground"
              aria-label="数据流对象列表分页"
            >
              <Button
                type="button"
                variant="outline"
                size="xs"
                aria-label="上一批对象"
                :disabled="eventPage === 1"
                @click="eventPage--"
              >
                <ChevronLeft class="size-3" />
              </Button>
              <span aria-live="polite">{{ eventPage }} / {{ eventPageCount }}</span>
              <Button
                type="button"
                variant="outline"
                size="xs"
                aria-label="下一批对象"
                :disabled="eventPage === eventPageCount"
                @click="eventPage++"
              >
                <ChevronRight class="size-3" />
              </Button>
            </nav>
          </div>

          <p
            v-if="filteredEvents.length === 0"
            class="rounded-md border border-dashed border-input px-3 py-6 text-center text-[12px] text-muted-foreground"
          >
            当前筛选条件下没有页面对象。
          </p>

          <ol
            v-else
            ref="eventList"
            class="m-0 min-h-0 list-none space-y-1.5 overflow-y-auto overscroll-contain scroll-p-1 p-1 [scrollbar-gutter:stable]"
            @mouseleave="emit('hover', undefined)"
          >
            <StreamEventCard
              v-for="item in displayedEvents"
              :key="item.key"
              v-model:annotated="showEventAnnotated"
              v-model:formatted="showEventFormatted"
              :item="item"
              :selected="item.key === selectedKey"
              :hovered="item.key === hoveredKey"
              :expanded="expandedKey === item.key"
              @click="handleCardClick(item)"
              @mouseenter="hoverEvent(item.pageNumber, item.event)"
              @focus="hoverEvent(item.pageNumber, item.event)"
              @blur="emit('hover', undefined)"
            />
          </ol>
        </template>
      </TabsContent>

      <TabsContent value="raw" class="min-h-0 flex-1 flex-col gap-2.5 data-[state=active]:flex">
        <StreamRawTab
          v-if="streamReady"
          :page-number="pageNumber"
          :filename="filename"
          :current-page="currentPage"
          :raw-stream="rawStream"
          :raw-loading="rawLoading"
          :raw-error="rawError"
          :active="active && subTab === 'raw'"
          :target-cos-ref="rawCosTarget"
          @retry="emit('retry-raw')"
          @open-cos-ref="emit('open-cos-ref', $event)"
        />
      </TabsContent>
      <TabsContent value="cos" class="min-h-0 flex-1 flex-col data-[state=active]:flex">
        <slot name="cos" />
      </TabsContent>
    </Tabs>
  </div>
</template>
