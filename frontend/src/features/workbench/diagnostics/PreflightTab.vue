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
      class="rounded-md border border-foreground/[0.08] bg-background px-3 py-6 text-center text-[12px] text-muted-foreground"
      role="status"
    >
      正在执行签章与表单预检体检…
    </p>

    <div
      v-else-if="error && !data"
      class="space-y-2 rounded-md border border-destructive/25 bg-destructive/[0.05] px-3 py-3 text-[12px] text-destructive"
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
        class="flex flex-wrap items-center justify-between gap-2 rounded-md border border-foreground/[0.08] bg-background px-3 py-2.5"
      >
        <div class="flex items-baseline gap-2">
          <span class="text-[11px] text-muted-foreground">预检健康分</span>
          <span
            class="font-mono text-[22px] font-bold tabular-nums leading-none"
            :class="scoreToneClass(data.score)"
          >
            {{ data.score }}
          </span>
        </div>
        <div class="flex flex-wrap items-center gap-1 text-[11px]">
          <button
            type="button"
            class="rounded-full border px-2 py-0.5 transition-colors"
            :class="
              filter === 'ALL'
                ? 'border-primary bg-primary text-primary-foreground'
                : 'border-foreground/[0.1] bg-card text-foreground'
            "
            @click="filter = 'ALL'"
          >
            全部 ({{ data.items.length }})
          </button>
          <button
            type="button"
            class="rounded-full border px-2 py-0.5 transition-colors"
            :class="
              filter === 'FAIL'
                ? 'border-destructive bg-destructive text-destructive-foreground'
                : 'border-destructive/30 bg-destructive/[0.06] text-destructive'
            "
            @click="filter = 'FAIL'"
          >
            失败 {{ data.failCount }}
          </button>
          <button
            type="button"
            class="rounded-full border px-2 py-0.5 transition-colors"
            :class="
              filter === 'WARN'
                ? 'border-amber-600 bg-amber-600 text-white'
                : 'border-amber-600/30 bg-amber-500/10 text-amber-800 dark:text-amber-200'
            "
            @click="filter = 'WARN'"
          >
            警告 {{ data.warnCount }}
          </button>
          <button
            type="button"
            class="rounded-full border px-2 py-0.5 transition-colors"
            :class="
              filter === 'PASS'
                ? 'border-emerald-600 bg-emerald-600 text-white'
                : 'border-emerald-600/30 bg-emerald-500/10 text-emerald-800 dark:text-emerald-200'
            "
            @click="filter = 'PASS'"
          >
            通过 {{ data.passCount }}
          </button>
        </div>
      </div>

      <p
        v-if="filteredItems.length === 0"
        class="rounded border border-foreground/[0.06] bg-background px-3 py-4 text-center text-[11px] text-muted-foreground"
      >
        当前筛选下无预检项
      </p>

      <div class="grid gap-2">
        <article
          v-for="item in filteredItems"
          :key="item.id"
          class="grid gap-1.5 rounded-md border bg-background p-2.5 text-[12px]"
          :class="
            item.severity === 'FAIL'
              ? 'border-destructive/35'
              : item.severity === 'WARN'
                ? 'border-amber-600/30'
                : 'border-foreground/[0.08]'
          "
        >
          <div class="flex items-start gap-2">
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
                  class="rounded bg-muted px-1.5 py-0.5 text-[10px] font-medium text-muted-foreground"
                >
                  {{ CATEGORY_LABELS[item.category] ?? item.category }}
                </span>
                <h4 class="font-semibold text-foreground">{{ item.title }}</h4>
              </div>
              <p class="mt-1 text-[11px] leading-relaxed text-muted-foreground">
                {{ item.detail }}
              </p>
              <p
                v-if="item.suggestion"
                class="mt-1 rounded bg-muted/45 px-2 py-1 text-[11px] leading-relaxed text-foreground/90"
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
