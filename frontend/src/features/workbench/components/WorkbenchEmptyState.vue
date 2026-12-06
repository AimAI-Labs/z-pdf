<script setup lang="ts">
import { ArrowLeftRight, FileText, LayoutGrid, Upload } from "@lucide/vue";
import { RouterLink } from "vue-router";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import type { Health } from "../api";

defineProps<{
  health?: Health;
  disabled: boolean;
}>();

const emit = defineEmits<{
  "pick-file": [];
  "open-base64": [];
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
</script>

<template>
  <div
    class="flex h-full min-h-[26rem] flex-col items-center justify-center bg-background px-6 py-16 text-center"
  >
    <div class="flex max-w-xl flex-col items-center gap-5">
      <div
        class="flex size-14 items-center justify-center rounded-lg border border-foreground/[0.06] bg-card"
        aria-hidden="true"
      >
        <FileText class="size-7 stroke-[1.5] text-foreground/80" />
      </div>
      <div class="space-y-3">
        <h2
          class="text-[32px] font-semibold leading-[1.12] tracking-[-0.025em] text-foreground text-balance sm:text-[40px]"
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
      <div class="flex flex-wrap items-center justify-center gap-3 pt-1">
        <Button
          type="button"
          variant="default"
          size="lg"
          :disabled="disabled"
          @click="emit('pick-file')"
        >
          <Upload class="size-4" />
          选择本地 PDF
        </Button>
        <Button type="button" variant="secondary-pill" size="lg" @click="emit('open-base64')">
          <ArrowLeftRight class="size-4" />
          打开 PDF ⇄ Base64
        </Button>
        <Button as-child variant="outline" size="lg" class="rounded-full">
          <RouterLink :to="{ name: 'composer' }">
            <LayoutGrid class="size-4" />
            表单控件拼装器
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
    </div>
  </div>
</template>
