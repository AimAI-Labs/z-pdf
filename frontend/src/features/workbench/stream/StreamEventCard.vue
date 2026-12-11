<script setup lang="ts">
import { ChevronDown, CircleHelp, Copy } from "@lucide/vue";
import { computed } from "vue";
import { Button } from "@/components/ui/button";
import { Collapsible, CollapsibleContent } from "@/components/ui/collapsible";
import { HoverCard, HoverCardContent, HoverCardTrigger } from "@/components/ui/hover-card";
import { Switch } from "@/components/ui/switch";
import { useClipboardCopy } from "@/lib/clipboard";
import type { StreamEvent } from "../api";
import type { TextSegment } from "../streamSearch";
import { formatEventRawContent } from "./rawStreamFormatter";
import { STREAM_EVENT_LABELS } from "./streamLabels";

export interface DisplayStreamEventItem {
  key: string;
  pageNumber: number;
  event: StreamEvent;
  matched: boolean;
  segments: TextSegment[];
  edgeWhitespace: boolean;
  metrics: { x: number; y: number; width: number; height: number } | null;
}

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

const pathLabels: Record<string, string> = {
  CURVE: "贝塞尔曲线",
  RECTANGLE: "矩形",
  POLYGON: "多边形",
  LINE: "直线",
  POLYLINE: "折线",
};

const annotationLabels: Record<string, string> = {
  Text: "便笺",
  Link: "链接",
  FreeText: "自由文本",
  Line: "线段",
  Square: "矩形",
  Circle: "椭圆",
  Polygon: "多边形",
  PolyLine: "折线",
  Highlight: "高亮",
  Underline: "下划线",
  Squiggly: "波浪线",
  StrikeOut: "删除线",
  Stamp: "图章",
  Caret: "插入标记",
  Ink: "墨迹",
  Popup: "弹出批注",
  FileAttachment: "附件",
  Sound: "音频",
  Movie: "影片",
  Screen: "媒体屏幕",
  PrinterMark: "印刷标记",
  TrapNet: "陷印网络",
  Watermark: "水印",
  "3D": "三维模型",
  Redact: "密文标记",
  RichMedia: "富媒体",
  Projection: "投影",
};

const SELECTED_CARD_TONES = {
  IMAGE: "border-cyan-600 bg-cyan-50/75 dark:border-cyan-400/60 dark:bg-cyan-500/10",
  VECTOR: "border-violet-600 bg-violet-50/75 dark:border-violet-400/60 dark:bg-violet-500/10",
  DEFAULT: "border-amber-600 bg-amber-50/80 dark:border-amber-400/60 dark:bg-amber-500/10",
} as const;

const HOVERED_CARD_TONES = {
  IMAGE: "border-cyan-500/80 bg-cyan-50/45 dark:border-cyan-400/50 dark:bg-cyan-500/8",
  VECTOR: "border-violet-500/80 bg-violet-50/45 dark:border-violet-400/50 dark:bg-violet-500/8",
  DEFAULT: "border-amber-500/80 bg-amber-50/55 dark:border-amber-400/50 dark:bg-amber-500/8",
} as const;

const props = defineProps<{
  item: DisplayStreamEventItem;
  selected: boolean;
  hovered: boolean;
  expanded: boolean;
  annotated: boolean;
  formatted: boolean;
}>();

const emit = defineEmits<{
  click: [];
  mouseenter: [];
  focus: [];
  blur: [];
  "update:annotated": [value: boolean];
  "update:formatted": [value: boolean];
}>();

const { copy } = useClipboardCopy({ errorMessage: "复制失败，请手动选中复制。" });

const displayedRawContent = computed(() => {
  if (!props.expanded || !props.item.event.rawContent) return "";
  return formatEventRawContent(props.item.event.rawContent, props.item.event.type, {
    annotated: props.annotated,
    formatted: props.formatted,
  });
});

const rawCopyMessage = computed(() => {
  if (props.formatted && props.annotated) return "已复制格式化与注释 Content 信息。";
  if (props.formatted) return "已复制格式化 Content 信息。";
  if (props.annotated) return "已复制带注释 Content 信息。";
  return "已复制原始 Content 信息。";
});

const parsedOmissions = computed(() => {
  const notes = props.item.event.rawOmissions;
  if (!notes?.length) return [];
  return notes.map((note) => {
    const idx = note.indexOf("：");
    if (idx <= 0) return { target: "", detail: note };
    return {
      target: note.slice(0, idx),
      detail: note.slice(idx + 1),
    };
  });
});

function toneBucket(type: StreamEvent["type"]): "IMAGE" | "VECTOR" | "DEFAULT" {
  if (type === "IMAGE") return "IMAGE";
  if (type === "LINE" || type === "PATH") return "VECTOR";
  return "DEFAULT";
}

const cardToneClass = computed(() => {
  const bucket = toneBucket(props.item.event.type);
  if (props.selected) return SELECTED_CARD_TONES[bucket];
  if (props.hovered) return HOVERED_CARD_TONES[bucket];
  if (props.item.matched) {
    return "border-amber-400/75 bg-amber-50/35 hover:bg-amber-50/60 dark:border-amber-400/40 dark:bg-amber-500/8 dark:hover:bg-amber-500/12";
  }
  return "border-foreground/[0.08] bg-card hover:bg-background";
});

const badgeToneClass = computed(() => {
  const type = props.item.event.type;
  if (type === "TEXT") {
    return "bg-amber-100/85 text-amber-900 dark:bg-amber-400/20 dark:text-amber-100";
  }
  if (type === "IMAGE") {
    return "bg-cyan-100/85 text-cyan-900 dark:bg-cyan-400/20 dark:text-cyan-100";
  }
  return "bg-violet-100/85 text-violet-900 dark:bg-violet-400/20 dark:text-violet-100";
});

const objectSubtypeLabel = computed(() => {
  const event = props.item.event;
  if (!("subtype" in event)) return "";
  if (event.type === "WIDGET") {
    return widgetLabels[event.subtype ?? ""] ?? event.subtype ?? "Widget";
  }
  if (event.type === "SHADING") {
    return shadingLabels[event.subtype ?? ""] ?? event.subtype ?? "";
  }
  if (event.type === "ANNOTATION" && event.subtype) {
    return annotationLabels[event.subtype] ?? event.subtype;
  }
  return event.subtype ?? "";
});

function formatNumber(value: number) {
  return Number.isFinite(value) ? value.toFixed(2) : "0.00";
}

function linePaintLabel(event: { stroke: boolean; fill: boolean }) {
  if (event.stroke && event.fill) return "描边 + 填充";
  if (event.stroke) return "描边";
  return event.fill ? "填充" : "";
}

function formatBBox(bbox: readonly number[]) {
  if (bbox.length !== 4) return null;
  return `[${bbox.map((v) => formatNumber(v)).join(", ")}]`;
}
</script>

<template>
  <li
    class="rounded-sm border transition-colors duration-150"
    :class="cardToneClass"
    @mouseenter="emit('mouseenter')"
  >
    <Collapsible :open="expanded && Boolean(item.event.rawContent)">
      <button
        type="button"
        :data-stream-key="item.key"
        class="w-full px-2.5 py-2 text-left focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring"
        :aria-current="selected ? 'true' : undefined"
        :aria-expanded="expanded"
        @click="emit('click')"
        @focus="emit('focus')"
        @blur="emit('blur')"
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
              :class="badgeToneClass"
            >
              {{ STREAM_EVENT_LABELS[item.event.type] }}
            </span>
          </div>

          <div class="flex min-w-0 items-center gap-1">
            <span
              v-if="item.event.type === 'TEXT' && (item.event.fontName || item.event.fontSize)"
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
              {{ item.event.inline ? "内联图片" : (item.event.resourceName ?? "图片资源") }}
            </span>
            <span
              v-else-if="'subtype' in item.event"
              class="truncate text-[10px] text-muted-foreground"
            >
              {{ objectSubtypeLabel }}
              <template v-if="item.event.name"> · {{ item.event.name }}</template>
            </span>
            <ChevronDown
              v-if="item.event.rawContent"
              class="size-3 shrink-0 text-muted-foreground transition-transform duration-200 motion-reduce:transition-none"
              :class="{ 'rotate-180': expanded }"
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
            <span v-if="item.event.segmentsTruncated" class="text-amber-800 dark:text-amber-300"
              >· 线段已截断</span
            >
          </div>
        </template>

        <template v-else-if="item.event.type === 'WIDGET' && item.event.signatureInfo">
          <div
            class="mt-1.5 grid gap-1 rounded-[5px] border border-foreground/[0.06] bg-background p-2 text-[11px] text-muted-foreground"
          >
            <div class="flex flex-wrap items-center gap-1.5">
              <span
                class="rounded-[4px] px-1.5 py-0.5 text-[10px] font-semibold"
                :class="
                  item.event.signatureInfo.signed
                    ? 'bg-emerald-100/80 text-emerald-900 dark:bg-emerald-500/20 dark:text-emerald-200'
                    : 'bg-foreground/[0.06] text-muted-foreground'
                "
              >
                {{ item.event.signatureInfo.signed ? "已签名" : "未签名域" }}
              </span>
              <span
                v-if="item.event.signatureInfo.subFilter || item.event.signatureInfo.filter"
                class="font-mono text-[10px] text-foreground"
              >
                {{ item.event.signatureInfo.filter ?? "-" }} /
                {{ item.event.signatureInfo.subFilter ?? "-" }}
              </span>
              <span
                v-if="
                  item.event.signatureInfo.widgetObjRef || item.event.signatureInfo.signatureObjRef
                "
                class="font-mono text-[10px]"
              >
                W={{ item.event.signatureInfo.widgetObjRef ?? "-" }}
                <template v-if="item.event.signatureInfo.signatureObjRef">
                  · V={{ item.event.signatureInfo.signatureObjRef }}
                </template>
              </span>
            </div>

            <div
              v-if="item.event.signatureInfo.signerName || item.event.signatureInfo.signingTime"
              class="flex flex-wrap gap-x-2.5 gap-y-0.5 text-[10px]"
            >
              <span v-if="item.event.signatureInfo.signerName" class="text-foreground">
                签章人：{{ item.event.signatureInfo.signerName }}
              </span>
              <span v-if="item.event.signatureInfo.signingTime" class="font-mono">
                时间：{{ item.event.signatureInfo.signingTime }}
              </span>
            </div>

            <div
              v-if="
                item.event.signatureInfo.reason ||
                item.event.signatureInfo.location ||
                item.event.signatureInfo.contactInfo
              "
              class="flex flex-wrap gap-x-2.5 gap-y-0.5 text-[10px]"
            >
              <span v-if="item.event.signatureInfo.reason">
                原因：{{ item.event.signatureInfo.reason }}
              </span>
              <span v-if="item.event.signatureInfo.location">
                地点：{{ item.event.signatureInfo.location }}
              </span>
              <span v-if="item.event.signatureInfo.contactInfo">
                联系：{{ item.event.signatureInfo.contactInfo }}
              </span>
            </div>

            <div
              v-if="
                item.event.signatureInfo.byteRange.length ||
                item.event.signatureInfo.contentsBytes !== null
              "
              class="flex flex-wrap gap-x-2.5 gap-y-0.5 font-mono text-[10px] tabular-nums"
            >
              <span v-if="item.event.signatureInfo.byteRange.length">
                ByteRange=[{{ item.event.signatureInfo.byteRange.join(", ") }}]
              </span>
              <span v-if="item.event.signatureInfo.contentsBytes !== null">
                /Contents={{ item.event.signatureInfo.contentsBytes }} B
                <template
                  v-if="
                    item.event.signatureInfo.contentsSlotBytes !== null &&
                    item.event.signatureInfo.contentsSlotBytes !==
                      item.event.signatureInfo.contentsBytes
                  "
                >
                  / 槽位 {{ item.event.signatureInfo.contentsSlotBytes }} B
                </template>
              </span>
            </div>

            <div
              v-if="
                item.event.signatureInfo.appearanceObjRef ||
                item.event.signatureInfo.appearanceStreamBytes !== null ||
                item.event.signatureInfo.hasSealImage
              "
              class="flex flex-wrap gap-x-2.5 gap-y-0.5 font-mono text-[10px] tabular-nums"
            >
              <span v-if="item.event.signatureInfo.appearanceObjRef">
                /AP={{ item.event.signatureInfo.appearanceObjRef }}
              </span>
              <span v-if="formatBBox(item.event.signatureInfo.appearanceBBox)">
                BBox={{ formatBBox(item.event.signatureInfo.appearanceBBox) }}
              </span>
              <span v-if="item.event.signatureInfo.appearanceStreamBytes !== null">
                外观流 {{ item.event.signatureInfo.appearanceStreamBytes }} B
              </span>
              <span v-if="item.event.signatureInfo.hasSealImage" class="font-sans text-foreground">
                含印章图
                <template
                  v-if="
                    item.event.signatureInfo.sealImageWidth !== null &&
                    item.event.signatureInfo.sealImageHeight !== null
                  "
                >
                  ({{ item.event.signatureInfo.sealImageWidth }}×{{
                    item.event.signatureInfo.sealImageHeight
                  }}px)
                </template>
              </span>
            </div>

            <div
              v-if="item.event.signatureInfo.flags.length"
              class="flex flex-wrap gap-1 text-[10px]"
            >
              <span
                v-for="flag in item.event.signatureInfo.flags"
                :key="flag"
                class="rounded-[3px] border border-foreground/[0.08] px-1 py-0 font-mono"
              >
                {{ flag }}
              </span>
            </div>
          </div>
        </template>

        <template
          v-else-if="
            (item.event.type === 'WIDGET' || item.event.type === 'ANNOTATION') && item.event.value
          "
        >
          <div
            class="mt-1.5 truncate rounded-[5px] bg-background px-2 py-1 font-mono text-[11px] text-foreground"
            :title="item.event.value"
          >
            {{ item.event.value }}
          </div>
        </template>

        <div
          v-if="item.event.type !== 'TEXT'"
          class="mt-1 flex flex-wrap items-center justify-between gap-1 font-mono text-[10px] tabular-nums text-muted-foreground"
        >
          <span v-if="item.metrics">
            x={{ formatNumber(item.metrics.x) }}, y={{ formatNumber(item.metrics.y) }}, w={{
              formatNumber(item.metrics.width)
            }}, h={{ formatNumber(item.metrics.height) }}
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
          <div class="flex flex-wrap items-center justify-between gap-1.5">
            <div class="inline-flex items-center gap-1">
              <span class="text-[11px] font-semibold text-foreground">
                #{{ item.event.index }} · 原始 Content
              </span>
              <HoverCard v-if="parsedOmissions.length > 0" :open-delay="120" :close-delay="120">
                <HoverCardTrigger as-child>
                  <button
                    type="button"
                    class="inline-flex size-4 items-center justify-center rounded-full text-amber-700 transition-colors hover:bg-amber-500/15 hover:text-amber-900 focus-visible:outline-2 focus-visible:outline-ring dark:text-amber-300 dark:hover:text-amber-100"
                    :aria-label="`查看 #${item.event.index} 原始 Content 省略详情（共 ${parsedOmissions.length} 项）`"
                  >
                    <CircleHelp class="size-3.5" aria-hidden="true" />
                  </button>
                </HoverCardTrigger>
                <HoverCardContent class="w-80 space-y-2 p-3 text-[11px] leading-relaxed">
                  <div
                    class="flex items-center justify-between gap-2 font-semibold text-foreground"
                  >
                    <span>已省略部分内容</span>
                    <span class="font-mono text-[10px] font-normal text-muted-foreground">
                      共 {{ parsedOmissions.length }} 项
                    </span>
                  </div>
                  <ul class="m-0 list-none space-y-1.5 p-0">
                    <li
                      v-for="(omission, idx) in parsedOmissions"
                      :key="idx"
                      class="flex items-start gap-1.5"
                    >
                      <span
                        aria-hidden="true"
                        class="mt-1.5 size-1 shrink-0 rounded-full bg-amber-600/80 dark:bg-amber-400/80"
                      />
                      <span class="min-w-0 break-words">
                        <span v-if="omission.target" class="font-mono font-medium text-foreground">
                          {{ omission.target }}：
                        </span>
                        <span class="text-muted-foreground">{{ omission.detail }}</span>
                      </span>
                    </li>
                  </ul>
                  <p
                    class="border-t border-foreground/[0.08] pt-1.5 text-[10px] text-muted-foreground"
                  >
                    可在「数据流 → COS 对象树」或「分层 → 修订层文件流」查看完整未折叠内容。
                  </p>
                </HoverCardContent>
              </HoverCard>
            </div>
            <div class="flex flex-wrap items-center gap-2">
              <label
                class="inline-flex cursor-pointer items-center gap-1.5 select-none text-[11px] text-muted-foreground hover:text-foreground"
                title="切换是否在 PDF 结构与指令旁显示中文注释"
              >
                <Switch
                  :model-value="annotated"
                  aria-label="注释"
                  @update:model-value="emit('update:annotated', $event)"
                />
                <span :class="annotated ? 'font-medium text-foreground' : ''">注释</span>
              </label>
              <label
                class="inline-flex cursor-pointer items-center gap-1.5 select-none text-[11px] text-muted-foreground hover:text-foreground"
                title="切换是否按块缩进与字典分行格式化显示"
              >
                <Switch
                  :model-value="formatted"
                  aria-label="格式化"
                  @update:model-value="emit('update:formatted', $event)"
                />
                <span :class="formatted ? 'font-medium text-foreground' : ''">格式化</span>
              </label>
              <span aria-hidden="true" class="h-3.5 w-px bg-border" />
              <Button
                type="button"
                variant="ghost"
                size="xs"
                class="h-6 px-1.5 text-[11px]"
                @click="void copy(displayedRawContent, undefined, rawCopyMessage)"
              >
                <Copy class="size-3" />
                复制
              </Button>
            </div>
          </div>
          <pre
            class="mt-1.5 max-h-72 overflow-auto rounded-[5px] bg-background p-2.5 font-mono text-[11px] leading-relaxed whitespace-pre-wrap break-all text-foreground select-text"
          ><code>{{ displayedRawContent }}</code></pre>
        </div>
      </CollapsibleContent>
    </Collapsible>
  </li>
</template>
