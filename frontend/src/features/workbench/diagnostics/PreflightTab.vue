<script setup lang="ts">
import {
  AlertTriangle,
  CheckCircle2,
  MapPin,
  Network,
  RefreshCw,
  SlidersHorizontal,
  XCircle,
} from "@lucide/vue";
import { computed, ref } from "vue";
import { Button } from "@/components/ui/button";
import type { PdfPreflightResult, PreflightSeverity } from "../api";

const props = defineProps<{
  data?: PdfPreflightResult;
  loading: boolean;
  error: string;
}>();

const emit = defineEmits<{
  retry: [];
  "jump-page": [pageNumber: number];
  "locate-field": [fieldName: string];
  "open-cos-ref": [objRef: string];
}>();

const filter = ref<"ALL" | PreflightSeverity>("ALL");

const CATEGORY_LABELS: Record<string, string> = {
  FONTS: "字体",
  TEXT_SEARCH: "文本",
  ACROFORM: "表单",
  SIGNING: "签章",
  SECURITY: "安全",
  SIZE: "体积",
};

const filteredItems = computed(() => {
  const items = props.data?.items ?? [];
  const ordered = [...items].sort((a, b) => rank(a.severity) - rank(b.severity));
  if (filter.value === "ALL") return ordered;
  return ordered.filter((item) => item.severity === filter.value);
});

function rank(severity: PreflightSeverity): number {
  if (severity === "FAIL") return 0;
  if (severity === "WARN") return 1;
  return 2;
}

function scoreToneClass(score: number): string {
  if (score >= 90) return "text-emerald-700 dark:text-emerald-300";
  if (score >= 70) return "text-amber-700 dark:text-amber-300";
  return "text-destructive";
}
</script>

<template>
  <div class="grid gap-3">
    <p
      v-if="loading && !data"
      class="rounded-[11px] border border-foreground/[0.08] bg-background/70 px-3.5 py-6 text-center text-[12px] text-muted-foreground"
      role="status"
    >
      正在执行签章与表单预检体检…
    </p>

    <div
      v-else-if="error && !data"
      class="space-y-2.5 rounded-[11px] border border-destructive/25 bg-destructive/[0.05] px-3.5 py-3 text-[12px] text-destructive"
      role="alert"
    >
      <p>{{ error }}</p>
      <Button type="button" variant="outline" size="xs" @click="emit('retry')">
        <RefreshCw class="size-3" />
        重试预检
      </Button>
    </div>

    <template v-else-if="data">
      <div
        class="flex flex-wrap items-center justify-between gap-2.5 rounded-[11px] border border-foreground/[0.06] bg-background/80 px-3.5 py-3"
      >
        <div class="flex items-baseline gap-2">
          <span class="text-[11px] font-semibold uppercase tracking-[0.05em] text-muted-foreground">
            健康度
          </span>
          <span
            class="font-display text-[26px] font-semibold leading-none tracking-[-0.02em] tabular-nums"
            :class="scoreToneClass(data.score)"
          >
            {{ data.score }}
          </span>
        </div>
        <div class="flex flex-wrap items-center gap-1.5 text-[11px] tabular-nums">
          <button
            type="button"
            class="rounded-full border px-2.5 py-0.5 tracking-[-0.01em] transition-[color,background-color,border-color,transform] duration-150 ease-out active:scale-[0.96] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              filter === 'ALL'
                ? 'border-primary/40 bg-primary/[0.08] font-semibold text-primary'
                : 'border-foreground/[0.08] bg-card text-muted-foreground hover:border-foreground/20 hover:text-foreground'
            "
            @click="filter = 'ALL'"
          >
            全部 {{ data.items.length }}
          </button>
          <button
            type="button"
            class="rounded-full border px-2.5 py-0.5 tracking-[-0.01em] transition-[color,background-color,border-color,transform] duration-150 ease-out active:scale-[0.96] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              filter === 'FAIL'
                ? 'border-destructive/45 bg-destructive/[0.12] font-semibold text-destructive'
                : 'border-foreground/[0.08] bg-card text-destructive/85 hover:border-destructive/30'
            "
            @click="filter = 'FAIL'"
          >
            失败 {{ data.failCount }}
          </button>
          <button
            type="button"
            class="rounded-full border px-2.5 py-0.5 tracking-[-0.01em] transition-[color,background-color,border-color,transform] duration-150 ease-out active:scale-[0.96] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              filter === 'WARN'
                ? 'border-amber-600/45 bg-amber-500/15 font-semibold text-amber-800 dark:text-amber-200'
                : 'border-foreground/[0.08] bg-card text-amber-700/90 hover:border-amber-600/30 dark:text-amber-300/90'
            "
            @click="filter = 'WARN'"
          >
            警告 {{ data.warnCount }}
          </button>
          <button
            type="button"
            class="rounded-full border px-2.5 py-0.5 tracking-[-0.01em] transition-[color,background-color,border-color,transform] duration-150 ease-out active:scale-[0.96] motion-reduce:active:scale-100 focus-visible:outline-2 focus-visible:outline-ring"
            :class="
              filter === 'PASS'
                ? 'border-emerald-600/45 bg-emerald-500/15 font-semibold text-emerald-800 dark:text-emerald-200'
                : 'border-foreground/[0.08] bg-card text-emerald-700/90 hover:border-emerald-600/30 dark:text-emerald-300/90'
            "
            @click="filter = 'PASS'"
          >
            通过 {{ data.passCount }}
          </button>
        </div>
      </div>

      <p
        v-if="filteredItems.length === 0"
        class="rounded-[11px] border border-foreground/[0.06] bg-background/70 px-3 py-5 text-center text-[12px] text-muted-foreground"
      >
        当前筛选下无预检项
      </p>

      <div class="grid gap-2">
        <article
          v-for="item in filteredItems"
          :key="item.id"
          class="grid gap-1.5 rounded-[11px] border bg-background/85 p-3 text-[12px]"
          :class="
            item.severity === 'FAIL'
              ? 'border-destructive/30'
              : item.severity === 'WARN'
                ? 'border-amber-600/25'
                : 'border-foreground/[0.08]'
          "
        >
          <div class="flex items-start gap-2.5">
            <XCircle
              v-if="item.severity === 'FAIL'"
              class="mt-0.5 size-4 shrink-0 text-destructive"
              aria-hidden="true"
            />
            <AlertTriangle
              v-else-if="item.severity === 'WARN'"
              class="mt-0.5 size-4 shrink-0 text-amber-600 dark:text-amber-400"
              aria-hidden="true"
            />
            <CheckCircle2
              v-else
              class="mt-0.5 size-4 shrink-0 text-emerald-600 dark:text-emerald-400"
              aria-hidden="true"
            />
            <div class="min-w-0 flex-1">
              <div class="flex flex-wrap items-center gap-1.5">
                <span
                  class="rounded-[5px] border border-foreground/[0.07] bg-card px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-[0.03em] text-muted-foreground"
                >
                  {{ CATEGORY_LABELS[item.category] ?? item.category }}
                </span>
                <h4 class="text-[13px] font-semibold tracking-[-0.012em] text-foreground">
                  {{ item.title }}
                </h4>
              </div>
              <p class="mt-1 text-[12px] leading-relaxed text-muted-foreground">
                {{ item.detail }}
              </p>
              <p
                v-if="item.suggestion"
                class="mt-1.5 rounded-sm border border-foreground/[0.06] bg-card px-2.5 py-1.5 text-[11px] leading-relaxed text-foreground/90"
              >
                建议：{{ item.suggestion }}
              </p>

              <div
                v-if="item.anchorPage || item.anchorField || item.anchorObjRef"
                class="mt-2 flex flex-wrap gap-1.5"
              >
                <Button
                  v-if="item.anchorPage"
                  type="button"
                  variant="secondary"
                  size="xs"
                  @click="emit('jump-page', item.anchorPage)"
                >
                  <MapPin class="size-3" />
                  第 {{ item.anchorPage }} 页
                </Button>
                <Button
                  v-if="item.anchorField"
                  type="button"
                  variant="secondary"
                  size="xs"
                  @click="emit('locate-field', item.anchorField)"
                >
                  <SlidersHorizontal class="size-3" />
                  定位字段 {{ item.anchorField }}
                </Button>
                <Button
                  v-if="item.anchorObjRef"
                  type="button"
                  variant="outline"
                  size="xs"
                  @click="emit('open-cos-ref', item.anchorObjRef)"
                >
                  <Network class="size-3" />
                  COS {{ item.anchorObjRef }}
                </Button>
              </div>
            </div>
          </div>
        </article>
      </div>
    </template>
  </div>
</template>
