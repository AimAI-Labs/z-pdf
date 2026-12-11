<script setup lang="ts">
import { AlertTriangle, CheckCircle2, Image, RefreshCw, Type } from "@lucide/vue";
import { computed, ref } from "vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { formatBytes } from "@/lib/format";
import type { PdfResourcesResult } from "../api";

const props = defineProps<{
  data?: PdfResourcesResult;
  loading: boolean;
  error: string;
}>();

const emit = defineEmits<{
  retry: [];
  "open-cos-ref": [objRef: string];
  "jump-page": [pageNumber: number];
}>();

const fontFilter = ref<"all" | "issues">("all");
const section = ref<"overview" | "fonts" | "images" | "objects">("overview");

const BUCKET_COLORS: Record<string, string> = {
  IMAGES: "bg-sky-500",
  FONTS: "bg-violet-500",
  CONTENT_STREAMS: "bg-amber-500",
  APPEARANCES: "bg-emerald-500",
  XFA: "bg-rose-500",
  METADATA: "bg-teal-500",
  XREF_OBJSTM: "bg-indigo-500",
  EMBEDDED_FILES: "bg-orange-500",
  OTHER: "bg-slate-400",
  STRUCTURE: "bg-slate-300 dark:bg-slate-600",
};

const fontIssueCount = computed(
  () =>
    (props.data?.fonts ?? []).filter((f) => (!f.embedded && !f.standard14) || !f.hasToUnicode)
      .length,
);

const visibleFonts = computed(() => {
  const list = props.data?.fonts ?? [];
  if (fontFilter.value === "all") return list;
  return list.filter((f) => (!f.embedded && !f.standard14) || !f.hasToUnicode);
});

function sharePercent(bytes: number): string {
  const total = props.data?.fileBytes ?? 0;
  if (total <= 0) return "0%";
  const pct = (bytes / total) * 100;
  return pct < 0.1 && bytes > 0 ? "<0.1%" : `${pct.toFixed(1)}%`;
}
</script>

<template>
  <div class="grid gap-3">
    <p
      v-if="loading && !data"
      class="rounded-[11px] border border-foreground/[0.08] bg-background/70 px-3.5 py-6 text-center text-[12px] text-muted-foreground"
      role="status"
    >
      正在审计字体嵌入、图片资源与流体积构成…
    </p>

    <div
      v-else-if="error && !data"
      class="space-y-2.5 rounded-[11px] border border-destructive/25 bg-destructive/[0.05] px-3.5 py-3 text-[12px] text-destructive"
      role="alert"
    >
      <p>{{ error }}</p>
      <Button type="button" variant="outline" size="xs" @click="emit('retry')">
        <RefreshCw class="size-3" />
        重试审计
      </Button>
    </div>

    <template v-else-if="data">
      <div class="grid grid-cols-2 gap-2 sm:grid-cols-4">
        <div class="rounded-[11px] border border-foreground/[0.06] bg-background/80 px-3 py-2.5">
          <div class="text-[11px] text-muted-foreground">文件体积</div>
          <div
            class="mt-0.5 text-[15px] font-semibold tracking-[-0.015em] tabular-nums text-foreground"
          >
            {{ formatBytes(data.fileBytes) }}
          </div>
        </div>
        <div class="rounded-[11px] border border-foreground/[0.06] bg-background/80 px-3 py-2.5">
          <div class="text-[11px] text-muted-foreground">间接对象</div>
          <div
            class="mt-0.5 text-[15px] font-semibold tracking-[-0.015em] tabular-nums text-foreground"
          >
            {{ data.totalObjects }}
          </div>
        </div>
        <div class="rounded-[11px] border border-foreground/[0.06] bg-background/80 px-3 py-2.5">
          <div class="text-[11px] text-muted-foreground">字体 / 隐患</div>
          <div
            class="mt-0.5 text-[15px] font-semibold tracking-[-0.015em] tabular-nums text-foreground"
          >
            {{ data.fonts.length }}
            <span
              v-if="fontIssueCount > 0"
              class="ml-0.5 text-[11px] font-normal text-amber-700 dark:text-amber-300"
            >
              ({{ fontIssueCount }})
            </span>
          </div>
        </div>
        <div class="rounded-[11px] border border-foreground/[0.06] bg-background/80 px-3 py-2.5">
          <div class="text-[11px] text-muted-foreground">图片资源</div>
          <div
            class="mt-0.5 text-[15px] font-semibold tracking-[-0.015em] tabular-nums text-foreground"
          >
            {{ data.images.length }}
          </div>
        </div>
      </div>

      <div
        class="grid grid-cols-4 gap-0.5 rounded-[9px] bg-muted p-[2px]"
        role="tablist"
        aria-label="资源审计视角"
      >
        <button
          type="button"
          class="inline-flex items-center justify-center gap-1 rounded-[7px] px-1.5 py-1 text-[11px] transition-[color,background-color,transform] duration-150 ease-out active:scale-[0.97] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
          :class="
            section === 'overview'
              ? 'border border-foreground/[0.06] bg-card font-semibold text-foreground'
              : 'text-muted-foreground hover:text-foreground'
          "
          @click="section = 'overview'"
        >
          体积
        </button>
        <button
          type="button"
          class="inline-flex items-center justify-center gap-1 rounded-[7px] px-1.5 py-1 text-[11px] tabular-nums transition-[color,background-color,transform] duration-150 ease-out active:scale-[0.97] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
          :class="
            section === 'fonts'
              ? 'border border-foreground/[0.06] bg-card font-semibold text-foreground'
              : 'text-muted-foreground hover:text-foreground'
          "
          @click="section = 'fonts'"
        >
          <Type class="size-3" />
          {{ data.fonts.length }}
        </button>
        <button
          type="button"
          class="inline-flex items-center justify-center gap-1 rounded-[7px] px-1.5 py-1 text-[11px] tabular-nums transition-[color,background-color,transform] duration-150 ease-out active:scale-[0.97] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
          :class="
            section === 'images'
              ? 'border border-foreground/[0.06] bg-card font-semibold text-foreground'
              : 'text-muted-foreground hover:text-foreground'
          "
          @click="section = 'images'"
        >
          <Image class="size-3" />
          {{ data.images.length }}
        </button>
        <button
          type="button"
          class="inline-flex items-center justify-center gap-1 rounded-[7px] px-1.5 py-1 text-[11px] tabular-nums transition-[color,background-color,transform] duration-150 ease-out active:scale-[0.97] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
          :class="
            section === 'objects'
              ? 'border border-foreground/[0.06] bg-card font-semibold text-foreground'
              : 'text-muted-foreground hover:text-foreground'
          "
          @click="section = 'objects'"
        >
          Top {{ data.topObjects.length }}
        </button>
      </div>

      <div v-if="section === 'overview'" class="grid gap-2.5">
        <div
          class="flex h-2 w-full overflow-hidden rounded-full bg-muted"
          title="各资源类别体积占比"
        >
          <div
            v-for="bucket in data.buckets"
            :key="bucket.key"
            :class="BUCKET_COLORS[bucket.key] ?? 'bg-slate-400'"
            :style="{ flexGrow: Math.max(1, bucket.compressedBytes) }"
            :title="`${bucket.label}: ${formatBytes(bucket.compressedBytes)} (${sharePercent(bucket.compressedBytes)})`"
          />
        </div>
        <div class="grid gap-1.5">
          <div
            v-for="bucket in data.buckets"
            :key="bucket.key"
            class="flex items-center justify-between gap-2 rounded-sm border border-foreground/[0.07] bg-background/80 px-3 py-2 text-[12px]"
          >
            <div class="flex min-w-0 items-center gap-2">
              <span
                class="size-2.5 shrink-0 rounded-full"
                :class="BUCKET_COLORS[bucket.key] ?? 'bg-slate-400'"
              />
              <span class="truncate text-foreground">{{ bucket.label }}</span>
              <span
                v-if="bucket.objectCount > 0"
                class="text-[11px] tabular-nums text-muted-foreground"
              >
                {{ bucket.objectCount }} 流
              </span>
            </div>
            <div class="shrink-0 font-mono text-[11px] tabular-nums text-foreground">
              {{ formatBytes(bucket.compressedBytes) }}
              <span class="ml-1 text-[10px] text-muted-foreground">
                {{ sharePercent(bucket.compressedBytes) }}
              </span>
            </div>
          </div>
        </div>
      </div>

      <div v-else-if="section === 'fonts'" class="grid gap-2">
        <div class="flex items-center justify-between gap-2 text-[11px]">
          <span class="text-muted-foreground"> 缺 ToUnicode 可能导致提字乱码与关键字定位失效 </span>
          <button
            type="button"
            class="shrink-0 rounded-full border border-foreground/[0.1] bg-card px-2.5 py-0.5 text-[11px] text-foreground transition-[color,background-color,transform] duration-150 ease-out hover:bg-muted active:scale-[0.96] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
            @click="fontFilter = fontFilter === 'all' ? 'issues' : 'all'"
          >
            {{ fontFilter === "all" ? `仅看异常 (${fontIssueCount})` : "显示全部" }}
          </button>
        </div>
        <p
          v-if="visibleFonts.length === 0"
          class="rounded-[11px] border border-foreground/[0.06] bg-background/70 px-3 py-5 text-center text-[12px] text-muted-foreground"
        >
          无符合条件的字体记录
        </p>
        <div
          v-for="(font, idx) in visibleFonts"
          :key="`${font.objRef ?? font.name}-${idx}`"
          class="grid gap-1.5 rounded-[11px] border border-foreground/[0.08] bg-background/85 p-3 text-[12px]"
        >
          <div class="flex flex-wrap items-center justify-between gap-1.5">
            <span
              class="font-mono text-[12px] font-semibold tracking-[-0.01em] text-foreground break-all"
            >
              {{ font.name }}
            </span>
            <button
              v-if="font.objRef"
              type="button"
              class="rounded-[6px] border border-foreground/[0.1] bg-card px-1.5 py-0.5 font-mono text-[10px] text-primary transition-[background-color,transform] duration-150 ease-out hover:bg-primary/[0.08] active:scale-[0.95] motion-reduce:active:scale-100"
              title="在 COS 对象树中查看"
              @click="emit('open-cos-ref', font.objRef)"
            >
              {{ font.objRef }}
            </button>
          </div>
          <div class="flex flex-wrap items-center gap-1.5 text-[11px] text-muted-foreground">
            <span>{{ font.subtype }}</span>
            <span v-if="font.encoding">· {{ font.encoding }}</span>
            <span v-if="font.streamBytes > 0">· 字体流 {{ formatBytes(font.streamBytes) }}</span>
            <span class="tabular-nums">· 出现 {{ font.pageCount }} 页</span>
          </div>
          <div class="flex flex-wrap items-center gap-1.5 pt-0.5">
            <StatusBadge v-if="font.embedded" tone="ok">已嵌入</StatusBadge>
            <StatusBadge v-else-if="font.standard14">Standard 14</StatusBadge>
            <StatusBadge v-else tone="warn">未嵌入</StatusBadge>

            <StatusBadge v-if="font.subset">已子集化</StatusBadge>
            <StatusBadge v-else-if="font.embedded" tone="warn">未子集化</StatusBadge>

            <span
              class="inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[10px]"
              :class="
                font.hasToUnicode
                  ? 'border-emerald-600/25 bg-emerald-500/10 text-emerald-800 dark:text-emerald-200'
                  : 'border-amber-600/30 bg-amber-500/10 text-amber-800 dark:text-amber-200'
              "
            >
              <CheckCircle2 v-if="font.hasToUnicode" class="size-2.5" />
              <AlertTriangle v-else class="size-2.5" />
              {{ font.hasToUnicode ? "含 ToUnicode" : "缺 ToUnicode" }}
            </span>
          </div>
        </div>
      </div>

      <div v-else-if="section === 'images'" class="grid gap-1.5">
        <p
          v-if="data.images.length === 0"
          class="rounded-[11px] border border-foreground/[0.06] bg-background/70 px-3 py-5 text-center text-[12px] text-muted-foreground"
        >
          未检测到页面图片 XObject
        </p>
        <div
          v-for="(img, idx) in data.images"
          :key="`${img.objRef ?? img.resourceName}-${idx}`"
          class="flex flex-wrap items-center justify-between gap-2 rounded-[11px] border border-foreground/[0.08] bg-background/85 px-3 py-2.5 text-[12px]"
        >
          <div class="min-w-0 space-y-0.5">
            <div class="flex flex-wrap items-center gap-1.5 text-foreground">
              <span class="font-mono font-semibold">{{ img.resourceName }}</span>
              <span class="text-[11px] tabular-nums text-muted-foreground">
                {{ img.pixelWidth }}×{{ img.pixelHeight }}px
              </span>
              <button
                type="button"
                class="text-[11px] text-primary transition-transform active:scale-[0.96] hover:underline"
                @click="emit('jump-page', img.pageNumber)"
              >
                第 {{ img.pageNumber }} 页
              </button>
            </div>
            <div class="text-[11px] text-muted-foreground">
              {{ img.colorSpace ?? "Unknown" }} · {{ img.filter ?? "Raw" }}
              <span v-if="img.bitsPerComponent">· {{ img.bitsPerComponent }}bpc</span>
            </div>
          </div>
          <div class="flex shrink-0 items-center gap-1.5">
            <span class="font-mono text-[11px] tabular-nums">
              {{ formatBytes(img.compressedBytes) }}
            </span>
            <button
              v-if="img.objRef"
              type="button"
              class="rounded-[6px] border border-foreground/[0.1] bg-card px-1.5 py-0.5 font-mono text-[10px] text-primary transition-[background-color,transform] duration-150 ease-out hover:bg-primary/[0.08] active:scale-[0.95] motion-reduce:active:scale-100"
              @click="emit('open-cos-ref', img.objRef)"
            >
              {{ img.objRef }}
            </button>
          </div>
        </div>
      </div>

      <div v-else class="grid gap-1.5">
        <div
          v-for="obj in data.topObjects"
          :key="obj.objRef"
          class="flex flex-wrap items-center justify-between gap-2 rounded-[11px] border border-foreground/[0.08] bg-background/85 px-3 py-2.5 text-[12px]"
        >
          <div class="min-w-0">
            <div class="flex flex-wrap items-center gap-1.5">
              <button
                type="button"
                class="font-mono font-semibold text-primary transition-transform active:scale-[0.96] hover:underline"
                @click="emit('open-cos-ref', obj.objRef)"
              >
                {{ obj.objRef }}
              </button>
              <span
                class="rounded-[5px] border border-foreground/[0.07] bg-card px-1.5 py-0.5 text-[10px] text-muted-foreground"
              >
                {{ obj.category }}
              </span>
              <span v-if="obj.subtype" class="font-mono text-[11px] text-muted-foreground">
                /{{ obj.subtype }}
              </span>
            </div>
          </div>
          <div class="shrink-0 font-mono text-[11px] tabular-nums text-foreground">
            {{ formatBytes(obj.compressedBytes) }}
            <span
              v-if="obj.uncompressedBytes > obj.compressedBytes"
              class="ml-1 text-[10px] text-muted-foreground"
            >
              (解压 {{ formatBytes(obj.uncompressedBytes) }})
            </span>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>
