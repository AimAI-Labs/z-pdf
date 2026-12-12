<script setup lang="ts">
import { Check, FileText, History, LoaderCircle, Stamp, Trash2, Upload } from "@lucide/vue";
import { computed, nextTick, useTemplateRef } from "vue";
import ScrollingText from "@/components/shared/ScrollingText.vue";
import { Button } from "@/components/ui/button";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { formatBytes } from "@/lib/format";
import type { RecentPdf } from "../api";
import { formatRecentSignatureTags } from "../signing/signatureLocateLabels";

const props = defineProps<{
  recentPdfs: readonly RecentPdf[];
  currentSha256?: string;
  deletingCacheKeys?: ReadonlySet<string>;
  clearingCache?: boolean;
  disabled: boolean;
  open: boolean;
  shortcutLabel: string;
}>();

const emit = defineEmits<{
  "update:open": [open: boolean];
  "open-recent": [sha256: string];
  "delete-recent": [sha256: string];
  "clear-recent": [];
  "pick-file": [];
}>();

const menuContainer = useTemplateRef<HTMLElement>("menuContainer");

const quickDigitLimit = computed(() => Math.min(props.recentPdfs.length, 9));
const quickHint = computed(() =>
  quickDigitLimit.value === 1 ? "↑↓ 选择 · 1 直达" : `↑↓ 选择 · 1-${quickDigitLimit.value} 直达`,
);

function formatRecentMeta(pdf: RecentPdf): string {
  const parts: string[] = [];
  if (pdf.pageCount > 0) parts.push(`${pdf.pageCount} 页`);
  if (pdf.format) parts.push(pdf.format);
  if (parts.length > 0) return parts.join(" · ");
  return pdf.byteLength > 0 ? `已缓存 · ${formatBytes(pdf.byteLength)}` : "已缓存";
}

function menuItems(): HTMLButtonElement[] {
  if (!menuContainer.value) return [];
  return [
    ...menuContainer.value.querySelectorAll<HTMLButtonElement>("button[data-recent-item]"),
  ].filter((item) => !item.disabled);
}

function focusInitialItem(event: Event): void {
  event.preventDefault();
  void nextTick(() => {
    const items = menuItems();
    if (items.length === 0) return;
    const firstSwitchable = items.find((item) => item.getAttribute("aria-current") !== "true");
    const target = firstSwitchable ?? items[0];
    if (target) {
      target.focus({ preventScroll: true });
      target.scrollIntoView({ block: "nearest" });
    }
  });
}

function selectRecent(sha256: string): void {
  emit("update:open", false);
  emit("open-recent", sha256);
}

function handlePickFile(): void {
  emit("update:open", false);
  emit("pick-file");
}

function handleMenuKeydown(event: KeyboardEvent): void {
  if (event.metaKey || event.ctrlKey || event.altKey) return;

  if (/^[1-9]$/.test(event.key)) {
    const idx = Number.parseInt(event.key, 10) - 1;
    const target = props.recentPdfs[idx];
    if (target) {
      event.preventDefault();
      selectRecent(target.sha256);
    }
    return;
  }

  if (!["ArrowDown", "ArrowUp", "Home", "End"].includes(event.key)) {
    return;
  }
  const items = menuItems();
  if (items.length === 0) return;

  event.preventDefault();
  const activeElement = document.activeElement as HTMLButtonElement | null;
  const currentIndex = activeElement ? items.indexOf(activeElement) : -1;

  let nextIndex = 0;
  if (event.key === "Home") {
    nextIndex = 0;
  } else if (event.key === "End") {
    nextIndex = items.length - 1;
  } else if (event.key === "ArrowDown") {
    nextIndex = currentIndex < 0 ? 0 : (currentIndex + 1) % items.length;
  } else {
    nextIndex = currentIndex <= 0 ? items.length - 1 : currentIndex - 1;
  }
  const target = items[nextIndex];
  if (target) {
    target.focus({ preventScroll: true });
    target.scrollIntoView({ block: "nearest" });
  }
}
</script>

<template>
  <Popover :open="open" @update:open="emit('update:open', $event)">
    <PopoverTrigger as-child>
      <Button
        type="button"
        variant="outline"
        size="icon"
        aria-label="最近解析的 PDF"
        aria-haspopup="menu"
        :aria-expanded="open"
        :disabled="disabled"
        :class="open ? 'border-primary text-primary' : ''"
        :title="`最近解析的 PDF（${shortcutLabel}）`"
      >
        <History aria-hidden="true" />
      </Button>
    </PopoverTrigger>

    <PopoverContent
      align="end"
      :collision-padding="8"
      class="w-80 p-1.5 sm:w-96"
      @open-auto-focus="focusInitialItem"
    >
      <div
        ref="menuContainer"
        role="menu"
        aria-label="最近解析的 PDF"
        class="grid grid-cols-1 gap-1 outline-none"
        @keydown="handleMenuKeydown"
      >
        <div
          class="flex items-center justify-between gap-2 px-2 py-1 text-[11px] text-muted-foreground"
        >
          <div class="flex items-center gap-1.5">
            <span class="font-medium text-foreground">最近解析的 PDF</span>
            <span
              class="rounded-full border border-border bg-muted/60 px-1.5 py-0.2 text-[10px] font-medium tabular-nums text-muted-foreground"
            >
              {{ recentPdfs.length }}
            </span>
          </div>
          <span class="max-sm:hidden" aria-hidden="true">{{ quickHint }}</span>
        </div>

        <ul
          class="flex max-h-[min(22rem,55dvh)] flex-col gap-0.5 overflow-y-auto overscroll-contain pr-0.5"
        >
          <li
            v-for="(pdf, index) in recentPdfs"
            :key="pdf.sha256"
            class="group flex items-center gap-1"
          >
            <button
              type="button"
              role="menuitem"
              data-recent-item
              :aria-current="pdf.sha256 === currentSha256 ? 'true' : undefined"
              :disabled="disabled || clearingCache || deletingCacheKeys?.has(pdf.sha256)"
              class="flex min-h-10 min-w-0 flex-1 items-center gap-2.5 rounded-md px-2.5 py-2 text-left text-[13px] transition-colors hover:bg-muted focus-visible:bg-muted focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring disabled:opacity-50"
              @click="selectRecent(pdf.sha256)"
            >
              <span
                aria-hidden="true"
                :class="[
                  'flex h-5 min-w-5 shrink-0 items-center justify-center rounded-xs px-1 text-[11px] font-medium tabular-nums',
                  index < 9 || pdf.sha256 === currentSha256
                    ? 'border border-foreground/[0.1] bg-background text-muted-foreground'
                    : 'text-muted-foreground/70',
                ]"
              >
                <Check v-if="pdf.sha256 === currentSha256" class="size-3 text-primary" />
                <template v-else>{{ index + 1 }}</template>
              </span>

              <div class="min-w-0 flex-1">
                <div class="flex min-w-0 items-center gap-1.5">
                  <FileText class="size-3.5 shrink-0 text-muted-foreground" aria-hidden="true" />
                  <ScrollingText
                    :text="pdf.name"
                    class="min-w-0 flex-1 font-medium text-foreground"
                  />
                </div>
                <div
                  class="mt-0.5 flex flex-wrap items-center gap-1.5 text-[11px] text-muted-foreground"
                >
                  <span class="tabular-nums">{{ formatRecentMeta(pdf) }}</span>
                  <span
                    v-for="tag in formatRecentSignatureTags(pdf)"
                    :key="tag"
                    class="inline-flex items-center gap-1 rounded-full border border-amber-600/25 bg-amber-50/90 px-1.5 py-0.2 text-[10px] text-amber-900 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-200"
                  >
                    <Stamp class="size-2.5" aria-hidden="true" />
                    {{ tag }}
                  </span>
                </div>
              </div>

              <span
                v-if="pdf.sha256 === currentSha256"
                class="shrink-0 rounded-full border border-primary/30 bg-primary/10 px-2 py-0.5 text-[10px] font-medium text-primary"
              >
                当前
              </span>
            </button>
            <button
              type="button"
              :aria-label="`删除缓存 ${pdf.name}`"
              title="删除该缓存"
              :disabled="disabled || clearingCache || deletingCacheKeys?.has(pdf.sha256)"
              class="inline-flex size-7 shrink-0 items-center justify-center rounded-md text-muted-foreground transition-colors hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-50"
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

        <hr class="my-0.5 border-border" />

        <div class="flex items-center gap-1">
          <button
            type="button"
            role="menuitem"
            data-recent-item
            :disabled="disabled"
            class="flex min-h-10 min-w-0 flex-1 items-center gap-2.5 rounded-md px-2.5 py-2 text-left text-[13px] text-foreground transition-colors hover:bg-muted focus-visible:bg-muted focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring disabled:opacity-50"
            @click="handlePickFile"
          >
            <Upload class="size-3.5 shrink-0 text-muted-foreground" aria-hidden="true" />
            <span>选择本地 PDF…</span>
          </button>
          <button
            type="button"
            :disabled="disabled || clearingCache"
            title="清空全部缓存的 PDF"
            class="inline-flex min-h-10 shrink-0 items-center gap-1.5 rounded-md px-2.5 py-2 text-[12px] text-muted-foreground transition-colors hover:bg-destructive/10 hover:text-destructive focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-50"
            @click="emit('clear-recent')"
          >
            <LoaderCircle
              v-if="clearingCache"
              class="size-3.5 motion-safe:animate-spin"
              aria-hidden="true"
            />
            <Trash2 v-else class="size-3.5" aria-hidden="true" />
            <span>清空</span>
          </button>
        </div>
      </div>
    </PopoverContent>
  </Popover>
</template>
