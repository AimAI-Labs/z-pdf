<script setup lang="ts">
import {
  ArrowLeftRight,
  BookOpen,
  FileText,
  LayoutGrid,
  LoaderCircle,
  Stamp,
  Trash2,
  Upload,
} from "@lucide/vue";
import { computed } from "vue";
import { RouterLink } from "vue-router";
import ShapeGrid from "@/components/bits/ShapeGrid.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { formatBytes } from "@/lib/format";
import { resolvedTheme } from "@/lib/theme";
import type { Health, RecentPdf } from "../api";
import { formatRecentSignatureTags } from "../signing/signatureLocateLabels";

defineProps<{
  health?: Health;
  disabled: boolean;
  recentPdfs: readonly RecentPdf[];
  deletingCacheKeys?: ReadonlySet<string>;
  clearingCache?: boolean;
  shortcutLabel?: string;
}>();

const emit = defineEmits<{
  "pick-file": [];
  "open-base64": [];
  "open-recent": [sha256: string];
  "delete-recent": [sha256: string];
  "clear-recent": [];
}>();

function formatCacheTtl(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds <= 0) return "指定时长";
  if (seconds >= 86400 && seconds % 86400 === 0) return `${seconds / 86400} 天`;
  if (seconds >= 3600 && seconds % 3600 === 0) return `${seconds / 3600} 小时`;
  if (seconds >= 60 && seconds % 60 === 0) return `${seconds / 60} 分钟`;
  if (seconds >= 3600) return `${Math.round(seconds / 3600)} 小时`;
  if (seconds >= 60) return `${Math.max(1, Math.round(seconds / 60))} 分钟`;
  return `${seconds} 秒`;
}

const gridTheme = computed(() =>
  resolvedTheme.value === "dark"
    ? {
        lineColor: "rgba(255, 255, 255, 0.11)",
        hoverColor: "#0a84ff",
        hoverFillColor: "#0a84ff",
        fillOpacity: 0.18,
        glow: 0.35,
      }
    : {
        lineColor: "rgba(29, 29, 31, 0.11)",
        hoverColor: "#0066cc",
        hoverFillColor: "#0066cc",
        fillOpacity: 0.14,
        glow: 0.25,
      },
);
</script>

<template>
  <div
    class="relative isolate flex min-h-full flex-col items-center justify-center overflow-hidden bg-background px-4 py-7 text-center sm:px-6 sm:py-16"
  >
    <div aria-hidden="true" class="pointer-events-none absolute inset-0 z-0">
      <ShapeGrid
        shape="square"
        :cell-size="44"
        :line-width="1"
        direction="diagonal"
        :speed="0.35"
        :line-color="gridTheme.lineColor"
        :hover-color="gridTheme.hoverColor"
        :hover-fill-color="gridTheme.hoverFillColor"
        :fill-opacity="gridTheme.fillOpacity"
        :radius="1.8"
        :trail="0.6"
        :glow="gridTheme.glow"
        :twinkle="0.32"
        :fade="0.55"
        :click-cascade="true"
        :intro="true"
        :paused="disabled"
        background-color="transparent"
      />
    </div>
    <div
      aria-hidden="true"
      class="pointer-events-none absolute inset-0 z-[1]"
      style="
        background: radial-gradient(
          ellipse 52% 44% at 50% 46%,
          color-mix(in srgb, var(--background) 64%, transparent) 0%,
          transparent 100%
        );
      "
    />
    <div class="relative z-10 flex w-full max-w-xl flex-col items-center gap-4 sm:gap-5">
      <div
        class="flex size-14 items-center justify-center rounded-lg border border-foreground/[0.06] bg-card/85 backdrop-blur-md"
        aria-hidden="true"
      >
        <FileText class="size-7 stroke-[1.5] text-foreground/80" />
      </div>
      <div class="space-y-3">
        <h2
          class="text-[clamp(1.5rem,0.75rem+5vw,2rem)] font-semibold leading-[1.12] tracking-[-0.025em] text-foreground text-balance sm:text-[40px]"
        >
          PDF 无状态处理工作台
        </h2>
        <p
          class="mx-auto max-w-lg text-[15px] leading-[1.5] tracking-[-0.014em] text-muted-foreground text-pretty sm:text-[17px]"
        >
          选择或拖入本地 PDF（≤ 25 MiB），即可离线预览、编辑 AcroForm
          字段、执行签章验签，或使用纯本地 PDF ⇄ Base64 互转工具。
        </p>
      </div>
      <div
        class="grid w-full max-w-sm grid-cols-2 gap-2.5 pt-1 max-sm:[&>:is(button,a)]:min-h-11 max-sm:[&>:is(button,a)]:px-2 sm:flex sm:max-w-none sm:flex-wrap sm:items-center sm:justify-center sm:gap-3"
      >
        <Button
          type="button"
          variant="default"
          size="lg"
          class="col-span-full"
          :disabled="disabled"
          @click="emit('pick-file')"
        >
          <Upload class="size-4" />
          选择本地 PDF
        </Button>
        <Button
          type="button"
          variant="secondary-pill"
          size="lg"
          class="col-span-full bg-background/65 backdrop-blur-xs"
          @click="emit('open-base64')"
        >
          <ArrowLeftRight class="size-4" />
          打开 PDF ⇄ Base64
        </Button>
        <Button as-child variant="outline" size="lg" class="rounded-full max-sm:text-[13px]">
          <RouterLink :to="{ name: 'composer' }">
            <LayoutGrid class="size-4" />
            表单控件拼装器
          </RouterLink>
        </Button>
        <Button as-child variant="outline" size="lg" class="rounded-full max-sm:text-[13px]">
          <RouterLink :to="{ name: 'stream-lab' }">
            <BookOpen class="size-4" />
            PDF 流实验室
          </RouterLink>
        </Button>
      </div>
      <StatusBadge v-if="health && !health.features.writeEnabled" tone="warn">只读模式</StatusBadge>
      <p class="pt-1 text-[12px] tracking-[-0.01em] text-apple-ink-48">
        {{
          health?.features.cacheEnabled
            ? `服务端按配置临时缓存上传文档（默认保留 ${formatCacheTtl(health.features.cacheTtlSeconds ?? 86400)}），到期自动清理`
            : "所有文档仅驻留于当前浏览器内存，服务端不落盘保存"
        }}
      </p>
      <section v-if="recentPdfs.length" class="w-full max-w-md space-y-2 text-left">
        <div class="flex items-center justify-between gap-2">
          <div class="flex items-center gap-2">
            <h3 class="text-sm font-semibold">最近解析的 PDF</h3>
            <span
              class="rounded-full border border-border bg-card/85 px-1.5 py-0.5 text-[11px] font-medium tabular-nums text-muted-foreground"
            >
              {{ recentPdfs.length }}
            </span>
          </div>
          <div class="flex items-center gap-2">
            <span v-if="shortcutLabel" class="hidden text-xs text-muted-foreground sm:inline">
              按
              <kbd
                class="rounded-xs border border-foreground/15 bg-card px-1.5 py-0.5 text-[11px] font-medium text-foreground"
              >
                {{ shortcutLabel }}
              </kbd>
              随时快捷打开
            </span>
            <button
              type="button"
              :disabled="disabled || clearingCache"
              title="清空全部缓存的 PDF"
              class="inline-flex h-11 items-center gap-1 rounded-xs px-1.5 text-xs text-muted-foreground transition-colors hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-50 sm:h-6"
              @click="emit('clear-recent')"
            >
              <LoaderCircle
                v-if="clearingCache"
                class="size-3 motion-safe:animate-spin"
                aria-hidden="true"
              />
              <Trash2 v-else class="size-3" aria-hidden="true" />
              <span>清空</span>
            </button>
          </div>
        </div>
        <ul
          class="max-h-72 divide-y divide-border overflow-y-auto overscroll-contain rounded-lg border border-border bg-card/85 backdrop-blur-md"
        >
          <li v-for="(pdf, index) in recentPdfs" :key="pdf.sha256" class="flex items-center">
            <button
              type="button"
              class="flex min-h-11 min-w-0 flex-1 items-center gap-2.5 px-3 py-2 text-left text-sm hover:bg-muted focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring disabled:opacity-50 max-sm:flex-wrap sm:min-h-10"
              :disabled="disabled || clearingCache || deletingCacheKeys?.has(pdf.sha256)"
              @click="emit('open-recent', pdf.sha256)"
            >
              <span
                aria-hidden="true"
                class="flex h-5 min-w-5 shrink-0 items-center justify-center rounded-xs border border-foreground/[0.1] bg-card px-1 text-[11px] font-medium tabular-nums text-muted-foreground"
              >
                {{ index + 1 }}
              </span>
              <FileText
                class="size-4 shrink-0 text-muted-foreground max-sm:hidden"
                aria-hidden="true"
              />
              <span class="min-w-0 flex-1 truncate max-sm:basis-28" :title="pdf.name">{{
                pdf.name
              }}</span>
              <span
                v-for="tag in formatRecentSignatureTags(pdf)"
                :key="tag"
                class="inline-flex shrink-0 items-center gap-1 rounded-full border border-amber-600/25 bg-amber-50/90 px-2 py-0.5 text-[11px] text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-200"
              >
                <Stamp class="size-3" aria-hidden="true" />
                {{ tag }}
              </span>
              <span
                v-if="pdf.pageCount"
                class="shrink-0 text-xs tabular-nums text-muted-foreground"
              >
                {{ pdf.pageCount }} 页
              </span>
              <span
                v-else-if="pdf.byteLength > 0"
                class="shrink-0 text-xs tabular-nums text-muted-foreground"
              >
                {{ formatBytes(pdf.byteLength) }}
              </span>
            </button>
            <button
              type="button"
              :aria-label="`删除缓存 ${pdf.name}`"
              title="删除该缓存"
              :disabled="disabled || clearingCache || deletingCacheKeys?.has(pdf.sha256)"
              class="mr-1.5 inline-flex size-11 shrink-0 items-center justify-center rounded-sm text-muted-foreground transition-colors hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-50 sm:size-7"
              @click="emit('delete-recent', pdf.sha256)"
            >
              <LoaderCircle
                v-if="deletingCacheKeys?.has(pdf.sha256)"
                class="size-3.5 motion-safe:animate-spin"
                aria-hidden="true"
              />
              <Trash2 v-else class="size-3.5" aria-hidden="true" />
            </button>
          </li>
        </ul>
      </section>
    </div>
  </div>
</template>
