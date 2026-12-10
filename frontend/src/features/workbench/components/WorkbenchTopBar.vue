<script setup lang="ts">
import {
  ArrowLeftRight,
  Download,
  FileSearch,
  FolderOpen,
  LayoutGrid,
  PenLine,
  RotateCcw,
  Upload,
  X,
} from "@lucide/vue";
import { RouterLink } from "vue-router";
import AppTopBar from "@/components/shared/AppTopBar.vue";
import ScrollingText from "@/components/shared/ScrollingText.vue";
import StatusBadge from "@/components/ui/StatusBadge.vue";
import { Button } from "@/components/ui/button";
import { formatBytes } from "@/lib/format";
import type { Health, RecentPdf } from "../api";
import type { PdfSnapshot } from "../composables/useWorkbenchSnapshot";
import RecentPdfQuickOpen from "./RecentPdfQuickOpen.vue";

defineProps<{
  snapshot?: PdfSnapshot;
  health?: Health;
  base64Open: boolean;
  textEditOpen: boolean;
  textEditCount: number;
  busy: boolean;
  inspecting: boolean;
  canRestoreOriginal: boolean;
  recentPdfs: readonly RecentPdf[];
  recentOpen: boolean;
  recentShortcutLabel: string;
}>();

const emit = defineEmits<{
  "toggle-base64": [];
  "toggle-text-edit": [];
  "open-cache-dir": [];
  "pick-file": [];
  inspect: [];
  restore: [];
  download: [];
  close: [];
  "update:recent-open": [open: boolean];
  "open-recent": [sha256: string];
}>();
</script>

<template>
  <AppTopBar v-if="snapshot">
    <template #left>
      <h2
        class="min-w-0 max-w-[33vw] shrink text-[16px] font-semibold tracking-[-0.018em] text-foreground"
      >
        <ScrollingText :text="snapshot.filename" />
      </h2>
      <StatusBadge v-if="snapshot.kind === 'SIGNED'" class="shrink-0" tone="ok">已验签</StatusBadge>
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
      <small class="shrink-0 whitespace-nowrap text-[12px] tabular-nums text-muted-foreground">
        {{ snapshot.inspected ? `${snapshot.inspected.format} · ` : "" }}
        {{ snapshot.pageCount ? `${snapshot.pageCount} 页 · ` : "" }}
        {{ formatBytes(snapshot.bytes.byteLength) }}
      </small>
    </template>

    <template #right>
      <StatusBadge v-if="health && !health.features.writeEnabled" tone="warn">只读模式</StatusBadge>
      <Button
        v-if="health?.features.canOpenCacheDir"
        type="button"
        variant="outline"
        size="sm"
        title="在 Windows 资源管理器中打开本地 PDF 缓存目录"
        @click="emit('open-cache-dir')"
      >
        <FolderOpen class="size-3.5" />
        缓存目录
      </Button>
      <Button as-child variant="outline" size="sm">
        <RouterLink :to="{ name: 'composer' }">
          <LayoutGrid class="size-3.5" />
          表单拼装器
        </RouterLink>
      </Button>
      <Button
        type="button"
        variant="outline"
        size="sm"
        :class="base64Open ? 'border-primary text-primary' : ''"
        :aria-expanded="base64Open"
        aria-controls="base64-drawer"
        @click="emit('toggle-base64')"
      >
        <ArrowLeftRight class="size-3.5" />
        PDF ⇄ Base64
      </Button>
      <Button
        v-if="snapshot.inspected"
        type="button"
        variant="outline"
        size="sm"
        :class="textEditOpen ? 'border-primary bg-primary/10 text-primary' : ''"
        :aria-pressed="textEditOpen"
        :disabled="busy || inspecting"
        title="页面文本编辑：双击改字、拖动移位、Delete 删除"
        @click="emit('toggle-text-edit')"
      >
        <PenLine class="size-3.5" />
        文本编辑
        <span
          v-if="textEditCount > 0"
          class="rounded-full bg-primary/15 px-1.5 text-[10px] font-semibold tabular-nums text-primary"
        >
          {{ textEditCount }}
        </span>
      </Button>
      <RecentPdfQuickOpen
        v-if="recentPdfs.length > 0"
        :recent-pdfs="recentPdfs"
        :current-sha256="snapshot.inspected?.sha256"
        :disabled="busy || inspecting"
        :open="recentOpen"
        :shortcut-label="recentShortcutLabel"
        @update:open="emit('update:recent-open', $event)"
        @open-recent="emit('open-recent', $event)"
        @pick-file="emit('pick-file')"
      />
      <Button
        type="button"
        variant="outline"
        size="sm"
        :disabled="busy || inspecting"
        @click="emit('pick-file')"
      >
        <Upload class="size-3.5" />
        打开其他 PDF
      </Button>
      <Button
        v-if="!snapshot.inspected"
        type="button"
        variant="secondary"
        size="sm"
        :disabled="busy || inspecting"
        @click="emit('inspect')"
      >
        <FileSearch class="size-3.5" />
        {{ inspecting ? "正在解析…" : "解析字段与签章" }}
      </Button>
      <Button
        v-if="canRestoreOriginal"
        type="button"
        variant="outline"
        size="sm"
        :disabled="busy || inspecting"
        @click="emit('restore')"
      >
        <RotateCcw class="size-3.5" />
        恢复原件
      </Button>
      <Button
        type="button"
        variant="outline"
        size="sm"
        :disabled="busy || inspecting"
        @click="emit('download')"
      >
        <Download class="size-3.5" />
        下载当前 PDF
      </Button>
      <span aria-hidden="true" class="mx-0.5 h-5 w-px shrink-0 bg-foreground/10" />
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
    </template>
  </AppTopBar>

  <AppTopBar v-else>
    <template #left>
      <span class="truncate text-[13px] font-semibold tracking-[-0.01em] text-foreground">
        ZPDF 工作台
      </span>
    </template>
    <template v-if="recentPdfs.length > 0 || health?.features.canOpenCacheDir" #right>
      <Button
        v-if="health?.features.canOpenCacheDir"
        type="button"
        variant="outline"
        size="sm"
        title="在 Windows 资源管理器中打开本地 PDF 缓存目录"
        @click="emit('open-cache-dir')"
      >
        <FolderOpen class="size-3.5" />
        缓存目录
      </Button>
      <RecentPdfQuickOpen
        v-if="recentPdfs.length > 0"
        :recent-pdfs="recentPdfs"
        :disabled="busy || inspecting"
        :open="recentOpen"
        :shortcut-label="recentShortcutLabel"
        @update:open="emit('update:recent-open', $event)"
        @open-recent="emit('open-recent', $event)"
        @pick-file="emit('pick-file')"
      />
    </template>
  </AppTopBar>
</template>
