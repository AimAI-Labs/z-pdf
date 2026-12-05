<script setup lang="ts">
import {
  AlertTriangle,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Code2,
  Copy,
  Crosshair,
  Layers,
  RefreshCw,
  Search,
  X,
} from "@lucide/vue";
import { computed, nextTick, ref, useTemplateRef, watch } from "vue";
import { Button } from "@/components/ui/button";
import CodePreview from "@/components/ui/CodePreview.vue";
import { Collapsible, CollapsibleContent } from "@/components/ui/collapsible";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import type { PdfStreamResult, StreamEvent, StreamHighlight } from "./api";
import {
  findKeywordMatches,
  findSplitKeywordPages,
  formatBaselinePosition,
  hasEdgeWhitespace,
  splitHighlightSegments,
  streamEventKey,
  type KeywordMatch,
  type TextSegment,
} from "./streamSearch";

type EventFilter = "ALL" | StreamEvent["type"];
const EVENTS_PER_PAGE = 50;

const eventLabels: Record<StreamEvent["type"], string> = {
  TEXT: "文本",
  IMAGE: "图片",
  LINE: "线条",
  PATH: "矢量路径",
  SHADING: "渐变",
  XOBJECT: "外部对象",
  ANNOTATION: "批注",
  WIDGET: "表单控件",
};
const widgetLabels: Record<string, string> = {
  Text: "文本框",
  MultilineText: "多行文本框",
  Password: "密码框",
  FileSelect: "文件选择框",
  PushButton: "按钮",
  RadioButton: "单选按钮",
  CheckBox: "复选框",
  ComboBox: "组合框",
  ListBox: "列表框",
  Signature: "签名域",
};
const shadingLabels: Record<string, string> = {
  1: "函数渐变",
  2: "轴向渐变",
  3: "径向渐变",
  4: "自由三角网格",
  5: "晶格三角网格",
  6: "Coons 补片网格",
  7: "张量积补片网格",
};
const pathLabels = {
  CURVE: "贝塞尔曲线",
  RECTANGLE: "矩形",
  POLYGON: "多边形",
  LINE: "直线",
  POLYLINE: "折线",
};
const annotationLabels = new Map([
  ["Text", "便笺"],
  ["Link", "链接"],
  ["FreeText", "自由文本"],
  ["Line", "线段"],
  ["Square", "矩形"],
  ["Circle", "椭圆"],
  ["Polygon", "多边形"],
  ["PolyLine", "折线"],
  ["Highlight", "高亮"],
  ["Underline", "下划线"],
  ["Squiggly", "波浪线"],
  ["StrikeOut", "删除线"],
  ["Stamp", "图章"],
  ["Caret", "插入标记"],
  ["Ink", "墨迹"],
  ["Popup", "弹出批注"],
  ["FileAttachment", "附件"],
  ["Sound", "音频"],
  ["Movie", "影片"],
  ["Screen", "媒体屏幕"],
  ["PrinterMark", "印刷标记"],
  ["TrapNet", "陷印网络"],
  ["Watermark", "水印"],
  ["3D", "三维模型"],
  ["Redact", "密文标记"],
  ["RichMedia", "富媒体"],
  ["Projection", "投影"],
]);
type EventScope = "PAGE" | "MATCHES";

const props = defineProps<{
  stream?: PdfStreamResult;
  loading: boolean;
  error: string;
  pageNumber: number;
  selectedKey: string | null;
  hoveredKey?: string | null;
  revealToken?: number;
  keyword: string;
  active: boolean;
}>();

const emit = defineEmits<{
  retry: [];
  select: [payload: StreamHighlight & { eventIndex: number }];
  hover: [payload: (StreamHighlight & { eventIndex: number }) | undefined];
  "jump-page": [pageNumber: number];
  "update:keyword": [value: string];
}>();

const eventList = useTemplateRef<HTMLOListElement>("eventList");

const subTab = ref("events");
const typeFilter = ref<EventFilter>("ALL");
const scope = ref<EventScope>("PAGE");
const activeMatchCursor = ref(0);
const eventPage = ref(1);

const expandedKey = ref<string | null>(null);

function toggleRawContent(item: DisplayEventItem) {
  if (!item.event.rawContent) return;
  expandedKey.value = expandedKey.value === item.key ? null : item.key;
}

function handleCardClick(item: DisplayEventItem) {
  selectEvent(item.pageNumber, item.event);
  toggleRawContent(item);
}

function handleCardMouseEnter(item: DisplayEventItem) {
  hoverEvent(item.pageNumber, item.event);
}

function handleCardFocus(item: DisplayEventItem) {
  hoverEvent(item.pageNumber, item.event);
}

function handleCardBlur() {
  emit("hover", undefined);
}

function handleListMouseLeave() {
  emit("hover", undefined);
}

const pages = computed(() => props.stream?.pages ?? []);
const currentPage = computed(() =>
  pages.value.find((item) => item.pageNumber === props.pageNumber),
);
const matches = computed(() => findKeywordMatches(pages.value, props.keyword));
const splitPages = computed(() =>
  findSplitKeywordPages(pages.value, props.keyword, matches.value.length > 0),
);

const matchedPageCount = computed(
  () => new Set(matches.value.map((match) => match.pageNumber)).size,
);
const focusedMatch = computed<KeywordMatch | undefined>(() => {
  if (matches.value.length === 0) return undefined;
  const bounded = Math.min(activeMatchCursor.value, matches.value.length - 1);
  return matches.value[bounded];
});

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

interface DisplayEventItem extends EventItem {
  matched: boolean;
  /** 预计算的高亮分段，避免模板内每帧重算 splitHighlightSegments。 */
  segments: TextSegment[];
  /** 预计算的首尾/纯空白标记。 */
  edgeWhitespace: boolean;
  metrics: ReturnType<typeof rectMetrics> | null;
}

function toDisplayItem(item: EventItem, keyword: string): DisplayEventItem {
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
  return (Object.keys(eventLabels) as StreamEvent["type"][])
    .filter((type) => counts.has(type) || type === typeFilter.value)
    .map((type) => ({ type, label: eventLabels[type], count: counts.get(type) ?? 0 }));
});

function formatNumber(value: number) {
  return Number.isFinite(value) ? value.toFixed(2) : "0.00";
}

function linePaintLabel(event: { stroke: boolean; fill: boolean }) {
  if (event.stroke && event.fill) return "描边 + 填充";
  if (event.stroke) return "描边";
  return event.fill ? "填充" : "";
}

function formatByteLength(bytes: number) {
  if (bytes < 1024) return `${bytes} B`;
  return `${(bytes / 1024).toFixed(1)} KiB`;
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

async function revealEvent(targetKey: string) {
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
  targetEl?.scrollIntoView({ block: "nearest", inline: "nearest" });
}

watch(
  () => props.revealToken,
  (token) => {
    if (token && props.selectedKey) void revealEvent(props.selectedKey);
  },
);

watch([subTab, typeFilter, scope, eventPage], () => {
  emit("hover", undefined);
  expandedKey.value = null;
});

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

function onSearchKeydown(event: KeyboardEvent) {
  if (event.key !== "Enter") return;
  if (event.isComposing || event.keyCode === 229) return;
  event.preventDefault();
  if (matches.value.length === 0) return;
  if (event.shiftKey) jumpToMatch(activeMatchCursor.value - 1);
  else jumpToMatch(activeMatchCursor.value + 1);
}

async function copyText(value: string, successMessage: string) {
  if (!navigator.clipboard?.writeText) {
    toast.error("当前浏览器环境不支持一键复制。");
    return;
  }
  try {
    await navigator.clipboard.writeText(value);
    toast.success(successMessage);
  } catch {
    toast.error("复制失败，请手动选中复制。");
  }
}
</script>

<template>
  <div class="flex min-h-0 min-w-0 flex-1 flex-col gap-3.5">
    <p
      v-if="loading"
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

      <section
        class="shrink-0 space-y-2.5 rounded-md border border-foreground/[0.08] bg-background p-3"
        aria-label="关键字定位排查"
      >
        <label
          for="stream-keyword-input"
          class="flex items-center justify-between text-[12px] font-semibold tracking-[-0.01em] text-foreground"
        >
          <span>跨页关键字检索（严格区分大小写与空格）</span>
          <span v-if="keyword" class="font-normal tabular-nums text-muted-foreground">
            {{ matches.length }} 处命中
          </span>
        </label>

        <div class="relative flex items-center">
          <Search
            class="pointer-events-none absolute left-3 size-3.5 text-muted-foreground"
            aria-hidden="true"
          />
          <input
            id="stream-keyword-input"
            type="text"
            :value="keyword"
            placeholder="输入关键字模拟 text.contains(keywords)…"
            class="h-9 w-full rounded-full border border-input bg-card pr-8 pl-9 text-[13px] text-foreground transition-[border-color] duration-150 focus:border-ring focus:outline-2 focus:outline-offset-0 focus:outline-ring"
            @input="emit('update:keyword', ($event.target as HTMLInputElement).value)"
            @keydown="onSearchKeydown"
          />
          <button
            v-if="keyword"
            type="button"
            aria-label="清空关键字"
            class="absolute right-2 inline-flex size-5 items-center justify-center rounded-full text-muted-foreground transition-colors hover:bg-foreground/[0.06] hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-ring"
            @click="emit('update:keyword', '')"
          >
            <X class="size-3.5" />
          </button>
        </div>

        <template v-if="keyword">
          <div v-if="focusedMatch" class="space-y-2">
            <div class="flex flex-wrap items-center justify-between gap-1.5 text-[12px]">
              <span class="tabular-nums text-muted-foreground" role="status">
                共命中 {{ matches.length }} 处（{{ matchedPageCount }} 页）· 当前第
                {{ activeMatchCursor + 1 }}/{{ matches.length }} 处
              </span>
              <div class="flex items-center gap-1">
                <Button type="button" variant="secondary" size="xs" @click="jumpToMatch(0)">
                  <Crosshair class="size-3" />
                  定位首个
                </Button>
                <Button
                  type="button"
                  variant="outline"
                  size="xs"
                  aria-label="上一处命中"
                  :disabled="matches.length <= 1"
                  @click="jumpToMatch(activeMatchCursor - 1)"
                >
                  <ChevronLeft class="size-3" />
                </Button>
                <Button
                  type="button"
                  variant="outline"
                  size="xs"
                  aria-label="下一处命中"
                  :disabled="matches.length <= 1"
                  @click="jumpToMatch(activeMatchCursor + 1)"
                >
                  <ChevronRight class="size-3" />
                </Button>
              </div>
            </div>

            <div
              class="rounded-sm border border-amber-600/25 bg-amber-50/75 p-2.5 text-[11px] dark:border-amber-400/30 dark:bg-amber-500/10"
            >
              <div class="flex items-center justify-between gap-2">
                <span class="font-semibold text-amber-950 dark:text-amber-100">
                  基线坐标（第 {{ focusedMatch.pageNumber }} 页 · #{{ focusedMatch.eventIndex }}）
                </span>
                <Button
                  type="button"
                  variant="ghost"
                  size="xs"
                  class="min-h-5 px-1.5 text-[11px]"
                  @click="copyText(formatBaselinePosition(focusedMatch), '已复制关键字坐标。')"
                >
                  <Copy class="size-3" />
                  复制坐标
                </Button>
              </div>
              <dl
                class="mt-1.5 grid grid-cols-5 gap-1 font-mono text-[11px] tabular-nums text-amber-950 dark:text-amber-100"
              >
                <div class="rounded-[5px] bg-card px-1.5 py-1">
                  <dt class="text-[10px] text-muted-foreground">x</dt>
                  <dd>{{ formatNumber(focusedMatch.event.baseline.x) }}</dd>
                </div>
                <div class="rounded-[5px] bg-card px-1.5 py-1">
                  <dt class="text-[10px] text-muted-foreground">y</dt>
                  <dd>{{ formatNumber(focusedMatch.event.baseline.y) }}</dd>
                </div>
                <div class="rounded-[5px] bg-card px-1.5 py-1">
                  <dt class="text-[10px] text-muted-foreground">w</dt>
                  <dd>{{ formatNumber(focusedMatch.event.baseline.width) }}</dd>
                </div>
                <div class="rounded-[5px] bg-card px-1.5 py-1">
                  <dt class="text-[10px] text-muted-foreground">h</dt>
                  <dd>{{ formatNumber(focusedMatch.event.baseline.height) }}</dd>
                </div>
                <div class="rounded-[5px] bg-card px-1.5 py-1">
                  <dt class="text-[10px] text-muted-foreground">page</dt>
                  <dd>{{ focusedMatch.pageNumber }}</dd>
                </div>
              </dl>
            </div>
          </div>

          <div
            v-else-if="splitPages.length > 0"
            class="space-y-1.5 rounded-sm border border-amber-600/25 bg-amber-50/75 px-2.5 py-2 text-[12px] text-amber-950 dark:border-amber-400/30 dark:bg-amber-500/10 dark:text-amber-100"
            role="status"
          >
            <p class="font-semibold">单条 RENDER_TEXT 片段未完整命中，但拼接后存在该关键字：</p>
            <p class="text-[11px] text-amber-900 dark:text-amber-200">
              说明关键字在以下页面的 PDF 内容流中被拆分，导致 <code>text.contains()</code>
              无法直接匹配。
            </p>
            <div class="flex flex-wrap gap-1 pt-0.5">
              <Button
                v-for="splitPage in splitPages"
                :key="splitPage"
                type="button"
                variant="outline"
                size="xs"
                @click="emit('jump-page', splitPage)"
              >
                查看第 {{ splitPage }} 页切片
              </Button>
            </div>
          </div>

          <p v-else class="text-[12px] text-muted-foreground" role="status">
            未在已解析的文本渲染流中找到 “{{ keyword }}”。
          </p>
        </template>
      </section>

      <Tabs
        :model-value="subTab"
        activation-mode="manual"
        :unmount-on-hide="false"
        class="flex min-h-0 flex-1 flex-col gap-2.5"
        @update:model-value="
          (value) => {
            subTab = String(value);
          }
        "
      >
        <TabsList aria-label="数据流视图" class="shrink-0">
          <TabsTrigger value="events" class="px-2 text-[12px]">
            <Layers class="size-3.5" />
            页面对象
          </TabsTrigger>
          <TabsTrigger value="raw" class="px-2 text-[12px]">
            <Code2 class="size-3.5" />
            原始 Content Stream
          </TabsTrigger>
        </TabsList>

        <TabsContent
          value="events"
          class="min-h-0 flex-1 flex-col gap-2.5 data-[state=active]:flex"
        >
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
            @mouseleave="handleListMouseLeave"
          >
            <li
              v-for="item in displayedEvents"
              :key="item.key"
              class="rounded-sm border transition-colors duration-150"
              :class="
                item.key === selectedKey
                  ? item.event.type === 'IMAGE'
                    ? 'border-cyan-600 bg-cyan-50/75 dark:border-cyan-400/60 dark:bg-cyan-500/10'
                    : item.event.type === 'LINE' || item.event.type === 'PATH'
                      ? 'border-violet-600 bg-violet-50/75 dark:border-violet-400/60 dark:bg-violet-500/10'
                      : 'border-amber-600 bg-amber-50/80 dark:border-amber-400/60 dark:bg-amber-500/10'
                  : item.key === hoveredKey
                    ? item.event.type === 'IMAGE'
                      ? 'border-cyan-500/80 bg-cyan-50/45 dark:border-cyan-400/50 dark:bg-cyan-500/8'
                      : item.event.type === 'LINE' || item.event.type === 'PATH'
                        ? 'border-violet-500/80 bg-violet-50/45 dark:border-violet-400/50 dark:bg-violet-500/8'
                        : 'border-amber-500/80 bg-amber-50/55 dark:border-amber-400/50 dark:bg-amber-500/8'
                    : item.matched
                      ? 'border-amber-400/75 bg-amber-50/35 hover:bg-amber-50/60 dark:border-amber-400/40 dark:bg-amber-500/8 dark:hover:bg-amber-500/12'
                      : 'border-foreground/[0.08] bg-card hover:bg-background'
              "
              @mouseenter="handleCardMouseEnter(item)"
            >
              <Collapsible :open="expandedKey === item.key && Boolean(item.event.rawContent)">
                <button
                  type="button"
                  :data-stream-key="item.key"
                  class="w-full px-2.5 py-2 text-left focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring"
                  :aria-expanded="expandedKey === item.key"
                  @click="handleCardClick(item)"
                  @focus="handleCardFocus(item)"
                  @blur="handleCardBlur"
                >
                  <div class="flex flex-wrap items-center justify-between gap-1.5 text-[11px]">
                    <div class="flex items-center gap-1.5">
                      <span class="font-mono text-muted-foreground">#{{ item.event.index }}</span>
                      <span
                        class="rounded-[5px] bg-background px-1.5 py-0.5 font-mono text-[10px] text-muted-foreground"
                      >
                        P{{ item.pageNumber }}
                      </span>
                      <span
                        class="rounded-[5px] px-1.5 py-0.5 text-[10px] font-semibold"
                        :class="
                          item.event.type === 'TEXT'
                            ? 'bg-amber-100/85 text-amber-900 dark:bg-amber-400/20 dark:text-amber-100'
                            : item.event.type !== 'IMAGE'
                              ? 'bg-violet-100/85 text-violet-900 dark:bg-violet-400/20 dark:text-violet-100'
                              : 'bg-cyan-100/85 text-cyan-900 dark:bg-cyan-400/20 dark:text-cyan-100'
                        "
                      >
                        {{ eventLabels[item.event.type] }}
                      </span>
                    </div>

                    <div class="flex min-w-0 items-center gap-1">
                      <span
                        v-if="
                          item.event.type === 'TEXT' && (item.event.fontName || item.event.fontSize)
                        "
                        class="max-w-[10rem] truncate text-[10px] text-muted-foreground"
                        :title="item.event.fontName ?? undefined"
                      >
                        {{ item.event.fontName ?? "未知字体" }}
                        <template v-if="item.event.fontSize !== null">
                          · {{ item.event.fontSize.toFixed(1) }}pt
                        </template>
                      </span>
                      <span
                        v-else-if="item.event.type === 'IMAGE'"
                        class="truncate text-[10px] text-muted-foreground"
                      >
                        {{
                          item.event.inline ? "内联图片" : (item.event.resourceName ?? "图片资源")
                        }}
                      </span>
                      <span
                        v-else-if="'subtype' in item.event"
                        class="truncate text-[10px] text-muted-foreground"
                      >
                        {{
                          item.event.type === "WIDGET"
                            ? (widgetLabels[item.event.subtype ?? ""] ??
                              item.event.subtype ??
                              "Widget")
                            : item.event.type === "SHADING"
                              ? (shadingLabels[item.event.subtype ?? ""] ?? item.event.subtype)
                              : item.event.type === "ANNOTATION" && item.event.subtype
                                ? (annotationLabels.get(item.event.subtype) ?? item.event.subtype)
                                : item.event.subtype
                        }}
                        <template v-if="item.event.name"> · {{ item.event.name }}</template>
                      </span>
                      <ChevronDown
                        v-if="item.event.rawContent"
                        class="size-3 shrink-0 text-muted-foreground transition-transform duration-200 motion-reduce:transition-none"
                        :class="{ 'rotate-180': expandedKey === item.key }"
                        aria-hidden="true"
                      />
                    </div>
                  </div>

                  <template v-if="item.event.type === 'TEXT'">
                    <div
                      class="mt-1.5 rounded-[5px] bg-background px-2 py-1 font-mono text-[12px] break-all whitespace-pre-wrap text-foreground"
                    >
                      <template v-if="item.event.text.length === 0">
                        <span class="italic text-muted-foreground">（空字符串）</span>
                      </template>
                      <template v-else>
                        <template v-for="(seg, segIdx) in item.segments" :key="segIdx">
                          <mark
                            v-if="seg.matched"
                            class="rounded-[3px] bg-amber-300/85 px-0.5 text-foreground dark:bg-amber-400/25 dark:text-amber-100"
                            >{{ seg.text }}</mark
                          >
                          <span v-else>{{ seg.text }}</span>
                        </template>
                      </template>
                    </div>
                    <div
                      class="mt-1 flex flex-wrap items-center justify-between gap-1 font-mono text-[10px] tabular-nums text-muted-foreground"
                    >
                      <span>
                        x={{ formatNumber(item.event.baseline.x) }}, y={{
                          formatNumber(item.event.baseline.y)
                        }}, w={{ formatNumber(item.event.baseline.width) }}, h={{
                          formatNumber(item.event.baseline.height)
                        }}
                      </span>
                      <span
                        v-if="item.edgeWhitespace"
                        class="rounded-[5px] bg-background px-1.5 py-0.5 font-sans text-[10px] text-amber-800 dark:text-amber-300"
                      >
                        含首尾/纯空白
                      </span>
                    </div>
                  </template>

                  <template v-else-if="item.event.type === 'LINE' || item.event.type === 'PATH'">
                    <div
                      class="mt-1.5 flex flex-wrap items-center gap-1.5 rounded-[5px] bg-background px-2 py-1 font-mono text-[11px] tabular-nums text-foreground"
                    >
                      <span>{{ item.event.segments.length }} 段</span>
                      <span v-if="item.event.shape">· {{ pathLabels[item.event.shape] }}</span>
                      <span v-if="item.event.stroke || item.event.fill"
                        >· {{ linePaintLabel(item.event) }}</span
                      >
                      <span v-if="item.event.clip">· 裁剪路径</span>
                      <span v-if="item.event.pattern">· 图案着色</span>
                      <template v-if="item.event.closed">
                        <span class="text-muted-foreground">·</span>
                        <span>闭合</span>
                      </template>
                      <template v-if="item.event.lineWidth !== null">
                        <span class="text-muted-foreground">·</span>
                        <span>线宽 {{ formatNumber(item.event.lineWidth) }}</span>
                      </template>
                      <span
                        v-if="item.event.segmentsTruncated"
                        class="text-amber-800 dark:text-amber-300"
                        >· 线段已截断</span
                      >
                    </div>
                  </template>

                  <div
                    v-if="item.event.type !== 'TEXT'"
                    class="mt-1 flex flex-wrap items-center justify-between gap-1 font-mono text-[10px] tabular-nums text-muted-foreground"
                  >
                    <span v-if="item.metrics">
                      x={{ formatNumber(item.metrics.x) }}, y={{ formatNumber(item.metrics.y) }},
                      w={{ formatNumber(item.metrics.width) }}, h={{
                        formatNumber(item.metrics.height)
                      }}
                    </span>
                    <span v-else>无边界坐标</span>
                    <span v-if="item.event.type === 'LINE' && item.event.segments[0]?.length === 4">
                      ({{ formatNumber(item.event.segments[0][0] ?? 0) }},
                      {{ formatNumber(item.event.segments[0][1] ?? 0) }}) → ({{
                        formatNumber(item.event.segments[0][2] ?? 0)
                      }}, {{ formatNumber(item.event.segments[0][3] ?? 0) }})
                    </span>
                    <span
                      v-if="
                        item.event.type === 'IMAGE' &&
                        item.event.pixelWidth !== null &&
                        item.event.pixelHeight !== null
                      "
                    >
                      {{ item.event.pixelWidth }} × {{ item.event.pixelHeight }} px
                    </span>
                  </div>
                </button>

                <CollapsibleContent>
                  <div v-if="item.event.rawContent" class="border-t border-foreground/[0.08] p-2">
                    <div class="flex items-center justify-between gap-2">
                      <span class="text-[11px] font-semibold text-foreground">
                        #{{ item.event.index }} · 原始 Content
                      </span>
                      <Button
                        type="button"
                        variant="ghost"
                        size="xs"
                        class="h-6 px-1.5 text-[11px]"
                        @click="copyText(item.event.rawContent, '已复制原始 Content 信息。')"
                      >
                        <Copy class="size-3" />
                        复制
                      </Button>
                    </div>
                    <pre
                      class="mt-1.5 max-h-72 overflow-auto rounded-[5px] bg-background p-2.5 font-mono text-[11px] leading-relaxed whitespace-pre-wrap break-all text-foreground select-text"
                    ><code>{{ item.event.rawContent }}</code></pre>
                  </div>
                </CollapsibleContent>
              </Collapsible>
            </li>
          </ol>
        </TabsContent>

        <TabsContent value="raw" class="min-h-0 flex-1 flex-col gap-2.5 data-[state=active]:flex">
          <div class="flex shrink-0 flex-wrap items-center justify-between gap-2 text-[12px]">
            <span class="text-muted-foreground">
              第 {{ pageNumber }} 页原始流
              <template v-if="currentPage?.contentStreamByteLength !== null && currentPage">
                （{{ formatByteLength(currentPage.contentStreamByteLength) }}）
              </template>
            </span>
          </div>

          <div
            v-if="currentPage?.contentStreamTruncated"
            class="flex shrink-0 items-start gap-2 rounded-md border border-amber-600/25 bg-amber-50/85 px-3 py-2 text-[12px] text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/10 dark:text-amber-100"
            role="status"
          >
            <AlertTriangle class="mt-0.5 size-3.5 shrink-0 text-amber-700 dark:text-amber-300" />
            <span v-if="currentPage.contentStreamByteLength === null">
              已达到整份 PDF 原始流 512 KiB 展示上限，已跳过第
              {{ pageNumber }} 页源码展开以保护内存。
            </span>
            <span v-else>
              第 {{ pageNumber }} 页原始流共
              {{
                formatByteLength(currentPage.contentStreamByteLength)
              }}，已按安全上限截断展示前部指令。
            </span>
          </div>

          <div
            v-if="currentPage?.contentStream"
            class="flex min-h-0 flex-1 flex-col gap-2 [&>button]:self-end"
          >
            <CodePreview
              v-if="active && subTab === 'raw'"
              :text="currentPage.contentStream"
              :title="`第 ${pageNumber} 页原始 Content Stream`"
              language="plaintext"
            >
              <Button
                type="button"
                variant="ghost"
                size="xs"
                @click="
                  copyText(currentPage.contentStream, `已复制第 ${pageNumber} 页原始流源码。`)
                "
              >
                <Copy class="size-3" />
                复制源码
              </Button>
            </CodePreview>
          </div>
          <p
            v-else
            class="rounded-md border border-dashed border-input px-3 py-6 text-center text-[12px] text-muted-foreground"
          >
            {{
              currentPage?.contentStreamTruncated
                ? "本页源码未展开。"
                : "当前页没有原始 Content Stream 内容。"
            }}
          </p>
        </TabsContent>
      </Tabs>
    </template>
  </div>
</template>
