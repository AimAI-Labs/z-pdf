<script setup lang="ts">
import {
  ArrowLeftRight,
  BookOpen,
  Download,
  FileSearch,
  FolderOpen,
  LayoutGrid,
  LoaderCircle,
  PenLine,
  RotateCcw,
  Upload,
  Wand2,
  X,
} from "@lucide/vue";
import { RouterLink } from "vue-router";
import AppTopBar from "@/components/shared/AppTopBar.vue";
import ToolbarOverflow from "@/components/shared/ToolbarOverflow.vue";
import ScrollingText from "@/components/shared/ScrollingText.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { formatBytes } from "@/lib/format";
import type { Health, PdfFormat, RecentPdf } from "../api";
import type { PdfSnapshot } from "../composables/useWorkbenchSnapshot";
import RecentPdfQuickOpen from "./RecentPdfQuickOpen.vue";

defineProps<{
  snapshot?: PdfSnapshot;
  currentSha256?: string;
  sourceInspected?: boolean;
  fallbackFormat?: PdfFormat;
  health?: Health;
  base64Open: boolean;
  textEditOpen: boolean;
  textEditCount: number;
  busy: boolean;
  inspecting: boolean;
  canRestoreOriginal: boolean;
  recentPdfs: readonly RecentPdf[];
  deletingCacheKeys: ReadonlySet<string>;
  clearingCache: boolean;
  recentOpen: boolean;
  recentShortcutLabel: string;
}>();

const emit = defineEmits<{
  "toggle-base64": [];
  "toggle-text-edit": [];
  "open-transform": [];
  "open-cache-dir": [];
  "pick-file": [];
  inspect: [];
  restore: [];
  download: [];
  close: [];
  "update:recent-open": [open: boolean];
  "open-recent": [sha256: string];
  "delete-recent": [sha256: string];
  "clear-recent": [];
}>();
</script>

<template>
  <AppTopBar v-if="snapshot">
    <template #left>
      <div
        class="flex min-w-0 items-center gap-2.5 max-sm:flex-col max-sm:items-start max-sm:gap-0.5"
      >
        <h2
          class="min-w-0 max-sm:w-full max-sm:text-[14px] sm:max-w-[33vw] shrink text-[16px] font-semibold tracking-[-0.018em] text-foreground"
        >
          <ScrollingText :text="snapshot.filename" />
        </h2>
        <div
          class="flex shrink-0 flex-wrap items-center gap-1.5 max-sm:max-w-full max-sm:[&>span]:px-1.5 max-sm:[&>span]:text-[11px]"
        >
          <StatusBadge v-if="snapshot.kind === 'REVISION'" class="shrink-0">修订层预览</StatusBadge>
          <StatusBadge v-else-if="snapshot.kind === 'SIGNED'" class="shrink-0" tone="ok"
            >已验签</StatusBadge
          >
          <StatusBadge v-else-if="snapshot.kind === 'MOCK_STAMPED'" class="shrink-0" tone="ok">
            已模拟盖章
          </StatusBadge>
          <StatusBadge v-else-if="snapshot.inspected?.hasSignature" class="shrink-0" tone="warn">
            检测到签名
          </StatusBadge>
          <StatusBadge v-else-if="snapshot.kind === 'EDITED'" class="shrink-0" tone="ok"
            >已编辑</StatusBadge
          >
          <StatusBadge v-else-if="snapshot.kind === 'LOCAL_PREVIEW'" class="shrink-0" tone="ok">
            仅本地预览
          </StatusBadge>
          <StatusBadge v-else class="shrink-0">本地原件</StatusBadge>
          <StatusBadge
            v-if="snapshot.cacheHit"
            class="shrink-0"
            tone="ok"
            title="本次解析直接读取服务端缓存，未重复上传文件"
          >
            命中缓存
          </StatusBadge>
        </div>
        <small
          class="max-lg:hidden shrink-0 whitespace-nowrap text-[12px] tabular-nums text-muted-foreground"
        >
          {{
            (snapshot.inspected?.format ??
            (snapshot.kind === "REVISION" ? fallbackFormat : undefined))
              ? `${snapshot.inspected?.format ?? fallbackFormat} · `
              : ""
          }}
          {{ snapshot.pageCount ? `${snapshot.pageCount} 页 · ` : "" }}
          {{ formatBytes(snapshot.bytes.byteLength) }}
        </small>
      </div>
    </template>

    <template #right>
      <ToolbarOverflow label="更多文档工具">
        <StatusBadge v-if="health && !health.features.writeEnabled" tone="warn"
          >只读模式</StatusBadge
        >
        <Button
          v-if="health?.features.canOpenCacheDir"
          type="button"
          variant="outline"
          size="icon"
          aria-label="打开缓存目录"
          title="在 Windows 资源管理器中打开本地 PDF 缓存目录"
          @click="emit('open-cache-dir')"
        >
          <FolderOpen aria-hidden="true" />
        </Button>
        <Button as-child variant="outline" size="icon">
          <RouterLink :to="{ name: 'composer' }" aria-label="表单拼装器" title="表单拼装器">
            <LayoutGrid aria-hidden="true" />
          </RouterLink>
        </Button>
        <Button as-child variant="outline" size="icon">
          <RouterLink
            :to="{ name: 'stream-lab' }"
            aria-label="PDF 流交互实验室"
            title="PDF 流交互实验室"
          >
            <BookOpen aria-hidden="true" />
          </RouterLink>
        </Button>
        <Button
          type="button"
          variant="outline"
          size="icon"
          :class="base64Open ? 'border-primary text-primary' : ''"
          aria-label="PDF ⇄ Base64"
          title="PDF ⇄ Base64"
          :aria-expanded="base64Open"
          aria-controls="base64-drawer"
          @click="emit('toggle-base64')"
        >
          <ArrowLeftRight aria-hidden="true" />
        </Button>
        <Button
          v-if="sourceInspected || snapshot.inspected"
          type="button"
          variant="outline"
          size="icon"
          :class="textEditOpen ? 'border-primary bg-primary/10 text-primary' : ''"
          :aria-pressed="textEditOpen"
          :disabled="busy || inspecting"
          aria-label="文本编辑"
          :title="`文本编辑（${textEditCount} 处改动）：双击改字、拖动移位、Delete 删除`"
          @click="emit('toggle-text-edit')"
        >
          <PenLine aria-hidden="true" />
        </Button>
        <Button
          v-if="(sourceInspected || snapshot.inspected) && health?.features.writeEnabled"
          type="button"
          variant="outline"
          size="icon"
          :disabled="busy || inspecting || snapshot.kind === 'REVISION'"
          aria-label="展平与清洗"
          title="AcroForm 展平（Flatten）与文档清洗净化（Sanitize）"
          @click="emit('open-transform')"
        >
          <Wand2 aria-hidden="true" />
        </Button>
        <Button
          type="button"
          variant="outline"
          size="icon"
          aria-label="打开其他 PDF"
          title="打开其他 PDF"
          :disabled="busy || inspecting"
          @click="emit('pick-file')"
        >
          <Upload aria-hidden="true" />
        </Button>
        <Button
          v-if="!snapshot.inspected && snapshot.kind !== 'REVISION'"
          type="button"
          variant="secondary"
          size="icon"
          :aria-label="inspecting ? '正在解析 PDF' : '解析字段与签章'"
          :title="inspecting ? '正在解析 PDF' : '解析字段与签章'"
          :disabled="busy || inspecting"
          @click="emit('inspect')"
        >
          <LoaderCircle v-if="inspecting" class="motion-safe:animate-spin" aria-hidden="true" />
          <FileSearch v-else aria-hidden="true" />
        </Button>
        <Button
          v-if="canRestoreOriginal"
          type="button"
          variant="outline"
          size="icon"
          aria-label="恢复原件"
          title="恢复原件"
          :disabled="busy || inspecting"
          @click="emit('restore')"
        >
          <RotateCcw aria-hidden="true" />
        </Button>
        <span
          aria-hidden="true"
          class="max-[1100px]:hidden mx-0.5 h-5 w-px shrink-0 bg-foreground/10"
        />
        <Button
          type="button"
          variant="outline"
          size="icon"
          class="shrink-0 text-muted-foreground hover:border-destructive/40 hover:bg-destructive/10 hover:text-destructive"
          aria-label="关闭 PDF，返回首页"
          title="关闭 PDF，返回首页"
          :disabled="busy || inspecting"
          @click="emit('close')"
        >
          <X class="size-4" aria-hidden="true" />
        </Button>
      </ToolbarOverflow>
      <RecentPdfQuickOpen
        v-if="recentPdfs.length > 0"
        :recent-pdfs="recentPdfs"
        :current-sha256="currentSha256"
        :deleting-cache-keys="deletingCacheKeys"
        :clearing-cache="clearingCache"
        :disabled="busy || inspecting"
        :open="recentOpen"
        :shortcut-label="recentShortcutLabel"
        @update:open="emit('update:recent-open', $event)"
        @open-recent="emit('open-recent', $event)"
        @delete-recent="emit('delete-recent', $event)"
        @clear-recent="emit('clear-recent')"
        @pick-file="emit('pick-file')"
      />
      <Button
        type="button"
        variant="outline"
        size="icon"
        aria-label="下载当前 PDF"
        title="下载当前 PDF"
        :disabled="busy || inspecting"
        @click="emit('download')"
      >
        <Download aria-hidden="true" />
      </Button>
    </template>
  </AppTopBar>

  <AppTopBar v-else>
    <template #left>
      <span class="truncate text-[13px] font-semibold tracking-[-0.01em] text-foreground">
        ZPDF<span class="max-[360px]:hidden"> 工作台</span>
      </span>
    </template>
    <template #right>
      <Button as-child variant="outline" size="icon">
        <RouterLink :to="{ name: 'composer' }" aria-label="表单拼装器" title="表单拼装器">
          <LayoutGrid aria-hidden="true" />
        </RouterLink>
      </Button>
      <Button as-child variant="outline" size="icon">
        <RouterLink
          :to="{ name: 'stream-lab' }"
          aria-label="PDF 流交互实验室"
          title="PDF 流交互实验室"
        >
          <BookOpen aria-hidden="true" />
        </RouterLink>
      </Button>
      <Button
        v-if="health?.features.canOpenCacheDir"
        type="button"
        variant="outline"
        size="icon"
        aria-label="打开缓存目录"
        title="在 Windows 资源管理器中打开本地 PDF 缓存目录"
        @click="emit('open-cache-dir')"
      >
        <FolderOpen aria-hidden="true" />
      </Button>
      <RecentPdfQuickOpen
        v-if="recentPdfs.length > 0"
        :recent-pdfs="recentPdfs"
        :deleting-cache-keys="deletingCacheKeys"
        :clearing-cache="clearingCache"
        :disabled="busy || inspecting"
        :open="recentOpen"
        :shortcut-label="recentShortcutLabel"
        @update:open="emit('update:recent-open', $event)"
        @open-recent="emit('open-recent', $event)"
        @delete-recent="emit('delete-recent', $event)"
        @clear-recent="emit('clear-recent')"
        @pick-file="emit('pick-file')"
      />
    </template>
  </AppTopBar>
</template>
