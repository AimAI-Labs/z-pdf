<script setup lang="ts">
import { Check, CircleAlert, Copy, Info, TriangleAlert, X } from "@lucide/vue";
import { computed, onBeforeUnmount, ref } from "vue";
import type { InfoNoticeTone } from "@/components/ui/InfoNotice.vue";
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@/components/ui/dialog";
import { toast } from "@/components/ui/toast";
import { formatByteCount, formatBytes } from "@/lib/format";
import { problemText, type InspectResult, type PdfFormat, type PdfVersionInfo } from "../api";
import { CROSS_REF_LABELS, formatPdfDate, type PdfTypeNotice } from "./pdfTypeNotice";
import type { PdfLocalMetadataInfo } from "./usePdfDocument";

const props = defineProps<{
  open: boolean;
  notice: PdfTypeNotice;
  filename?: string;
  byteLength: number;
  pageCount: number;
  pdfVersion: string;
  versionInfo?: PdfVersionInfo | null;
  localMetadata?: PdfLocalMetadataInfo | null;
  inspected?: InspectResult | null;
}>();

const emit = defineEmits<{
  "update:open": [boolean];
}>();

const READONLY_REASONS: Record<string, string> = {
  SIGNATURE_PRESENT: "文件包含数字签名，表单字段为只读。",
  XFA_VIEW_ONLY: "XFA 字段为只读。可预览的表单值显示在页面上。",
  PREVIEW_ONLY: "文件没有可编辑的 AcroForm 字段。",
  WRITE_DISABLED: "当前环境已关闭 PDF 写入。",
  NO_SUPPORTED_FIELDS: "这个表单没有可编辑字段。",
};

const FORMAT_LABELS: Record<PdfFormat, string> = {
  ACROFORM: "AcroForm 交互式表单",
  XFA: "XFA 表单",
  HYBRID_XFA: "混合 XFA / AcroForm 表单",
  PLAIN: "普通 PDF 文档",
};

const WARNING_LABELS: Record<string, string> = {
  UNSUPPORTED_FIELDS: "文档包含暂不支持在线编辑的字段类型，仅支持查看。",
};

const TONE_ICON_BOX: Record<InfoNoticeTone, string> = {
  neutral: "bg-foreground/[0.06] text-muted-foreground",
  info: "bg-primary/10 text-primary",
  warn: "bg-amber-500/15 text-amber-700 dark:text-amber-300",
  danger: "bg-destructive/12 text-destructive",
};

const TONE_BANNER_BOX: Record<InfoNoticeTone, string> = {
  neutral: "border-foreground/[0.08] bg-muted/40 text-foreground",
  info: "border-primary/20 bg-primary/[0.05] text-foreground",
  warn: "border-amber-600/25 bg-amber-50/75 text-amber-950 dark:border-amber-400/30 dark:bg-amber-500/12 dark:text-amber-100",
  danger: "border-destructive/25 bg-destructive/[0.06] text-destructive",
};

const copiedKey = ref<string | null>(null);
let copiedTimer: ReturnType<typeof setTimeout> | undefined;

onBeforeUnmount(() => {
  if (copiedTimer !== undefined) clearTimeout(copiedTimer);
});

async function copyText(key: string, value: string, label: string): Promise<void> {
  if (typeof navigator === "undefined" || !navigator.clipboard?.writeText) {
    toast.error(`当前环境不支持复制到剪贴板，请手动选择复制${label}。`);
    return;
  }
  try {
    await navigator.clipboard.writeText(value);
    copiedKey.value = key;
    if (copiedTimer !== undefined) clearTimeout(copiedTimer);
    copiedTimer = setTimeout(() => {
      copiedKey.value = null;
      copiedTimer = undefined;
    }, 1800);
    toast.success(`已复制${label}`);
  } catch {
    toast.error(`复制${label}失败，请检查浏览器剪贴板权限。`);
  }
}

const sourceLabel = computed(() => (props.inspected ? "已服务端解析" : "本地预览"));

const effectiveVersion = computed(
  () => props.versionInfo?.effectiveVersion || props.pdfVersion || "未知",
);

const headerVersionLabel = computed(() => {
  const header = props.versionInfo?.headerVersion;
  if (header) return `%PDF-${header}`;
  return props.inspected ? "未识别" : "需服务端解析";
});

const catalogVersionLabel = computed(() => {
  if (!props.inspected) return "需服务端解析";
  const catalogVer = props.versionInfo?.catalogVersion;
  return catalogVer ? `PDF ${catalogVer}` : "未覆盖（沿用文件头）";
});

const crossRefLabel = computed(() => {
  const rawType = props.versionInfo?.crossRefType;
  if (!rawType) return props.inspected ? "未知" : "需服务端解析";
  const label = CROSS_REF_LABELS[rawType];
  return label ? `${label} · ${rawType}` : rawType;
});

const linearizedValue = computed<boolean | undefined>(() => {
  if (props.versionInfo) return props.versionInfo.linearized;
  return props.localMetadata?.linearized;
});

const totalBytes = computed(() => props.inspected?.byteLength ?? props.byteLength);
const totalPages = computed(() => props.inspected?.pageCount ?? props.pageCount);

const readOnlyReasonText = computed(() => {
  const code = props.inspected?.reason;
  if (!code) return null;
  return READONLY_REASONS[code] ?? problemText(code);
});

const warningTexts = computed(() =>
  (props.inspected?.warnings ?? []).map((code) => WARNING_LABELS[code] ?? problemText(code)),
);

const producer = computed(
  () => props.versionInfo?.producer || props.localMetadata?.producer || null,
);
const creator = computed(() => props.versionInfo?.creator || props.localMetadata?.creator || null);
const title = computed(() => props.versionInfo?.title || props.localMetadata?.title || null);
const author = computed(() => props.versionInfo?.author || props.localMetadata?.author || null);
const subject = computed(() => props.versionInfo?.subject || props.localMetadata?.subject || null);
const keywords = computed(
  () => props.versionInfo?.keywords || props.localMetadata?.keywords || null,
);
const trapped = computed(() => props.versionInfo?.trapped || props.localMetadata?.trapped || null);
const language = computed(
  () => props.versionInfo?.language || props.localMetadata?.language || null,
);

const creationDateInfo = computed(() =>
  formatPdfDate(props.versionInfo?.creationDate || props.localMetadata?.creationDate),
);
const modDateInfo = computed(() =>
  formatPdfDate(props.versionInfo?.modDate || props.localMetadata?.modDate),
);

const hasAnyInfoMeta = computed(() =>
  Boolean(
    producer.value ||
    creator.value ||
    creationDateInfo.value ||
    modDateInfo.value ||
    title.value ||
    author.value ||
    subject.value ||
    keywords.value ||
    trapped.value,
  ),
);

const structureFlags = computed(() => {
  const tagged = props.versionInfo ? props.versionInfo.tagged : props.localMetadata?.tagged;
  const items: { label: string; active: boolean | undefined; detail?: string }[] = [
    { label: "Tagged PDF", active: tagged },
    { label: "XMP 元数据", active: props.versionInfo?.hasXmpMetadata },
    { label: "文档大纲", active: props.versionInfo?.hasOutlines },
    { label: "可选内容图层 (OCG)", active: props.versionInfo?.hasOptionalContent },
  ];
  return items;
});

const capabilityItems = computed(() => {
  const caps = props.inspected?.capabilities;
  if (!caps) return [];
  return [
    { label: "字段编辑", enabled: caps.canEdit },
    { label: "数字签章", enabled: caps.canSign },
    { label: "章位选取", enabled: caps.canPlaceSignature },
    { label: "签名验签", enabled: caps.canVerify },
  ];
});
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent
      class="flex max-h-[85dvh] max-w-[min(42rem,calc(100%-2rem))] flex-col overflow-hidden p-0"
    >
      <div
        class="flex shrink-0 items-start justify-between gap-3 border-b border-foreground/[0.06] px-6 py-4"
      >
        <div class="flex min-w-0 items-center gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-lg"
            :class="TONE_ICON_BOX[notice.tone]"
          >
            <CircleAlert v-if="notice.tone === 'danger'" class="size-4.5" aria-hidden="true" />
            <TriangleAlert v-else-if="notice.tone === 'warn'" class="size-4.5" aria-hidden="true" />
            <Info v-else class="size-4.5" aria-hidden="true" />
          </div>
          <div class="min-w-0">
            <DialogTitle class="text-[16px] font-semibold tracking-[-0.015em] text-foreground">
              PDF 文档详细信息
            </DialogTitle>
            <DialogDescription class="mt-0.5 truncate text-[12px] text-muted-foreground">
              <span v-if="filename">{{ filename }} · </span>
              <span>{{ sourceLabel }}</span>
            </DialogDescription>
          </div>
        </div>
        <DialogClose as-child>
          <button
            type="button"
            class="flex size-7 shrink-0 items-center justify-center rounded-md text-muted-foreground transition-colors hover:bg-accent hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring"
            aria-label="关闭弹窗"
          >
            <X class="size-4" aria-hidden="true" />
          </button>
        </DialogClose>
      </div>

      <div
        class="min-h-0 flex-1 space-y-5 overflow-y-auto overscroll-contain px-6 py-4 text-[13px]"
      >
        <section class="rounded-lg border px-3.5 py-3" :class="TONE_BANNER_BOX[notice.tone]">
          <p class="font-medium leading-snug">{{ notice.title }}</p>
          <p class="mt-1 text-[12px] leading-relaxed opacity-90">{{ notice.summary }}</p>
          <p v-if="readOnlyReasonText" class="mt-1.5 text-[12px] leading-relaxed opacity-85">
            只读原因：{{ readOnlyReasonText }}
          </p>
          <ul
            v-if="warningTexts.length > 0"
            class="mt-1.5 list-disc space-y-0.5 pl-4 text-[12px] leading-relaxed opacity-90"
          >
            <li v-for="warning in warningTexts" :key="warning">{{ warning }}</li>
          </ul>
        </section>

        <section class="space-y-2.5">
          <h2 class="text-[11px] font-semibold uppercase tracking-[0.06em] text-muted-foreground">
            版本与文件结构
          </h2>
          <dl
            class="grid grid-cols-1 gap-x-6 gap-y-3 rounded-lg border border-foreground/[0.06] bg-background/60 p-3.5 sm:grid-cols-2"
          >
            <div>
              <dt class="text-[11px] text-muted-foreground">生效版本与规范</dt>
              <dd class="mt-0.5 font-medium text-foreground">
                PDF {{ effectiveVersion }}
                <span v-if="versionInfo?.standardLabel" class="font-normal text-muted-foreground">
                  （{{ versionInfo.standardLabel }}）
                </span>
              </dd>
            </div>

            <div>
              <dt class="text-[11px] text-muted-foreground">文件头 / Catalog /Version</dt>
              <dd class="mt-0.5 text-foreground">
                <span class="font-mono text-[12px]">{{ headerVersionLabel }}</span>
                <span class="mx-1 text-muted-foreground">·</span>
                <span>{{ catalogVersionLabel }}</span>
              </dd>
            </div>

            <div>
              <dt class="text-[11px] text-muted-foreground">交叉引用结构</dt>
              <dd class="mt-0.5 text-foreground">{{ crossRefLabel }}</dd>
            </div>

            <div>
              <dt class="text-[11px] text-muted-foreground">线性化 (Fast Web View)</dt>
              <dd class="mt-0.5 text-foreground">
                {{ linearizedValue === undefined ? "需服务端解析" : linearizedValue ? "是" : "否" }}
              </dd>
            </div>

            <div>
              <dt class="text-[11px] text-muted-foreground">文件大小</dt>
              <dd class="mt-0.5 tabular-nums text-foreground">
                {{ formatBytes(totalBytes) }}
                <span class="text-[12px] text-muted-foreground">
                  （{{ formatByteCount(totalBytes) }} 字节）
                </span>
              </dd>
            </div>

            <div>
              <dt class="text-[11px] text-muted-foreground">文档规模</dt>
              <dd class="mt-0.5 tabular-nums text-foreground">
                {{ totalPages }} 页
                <span v-if="versionInfo?.objectCount" class="text-[12px] text-muted-foreground">
                  · {{ formatByteCount(versionInfo.objectCount) }} 个间接对象
                </span>
              </dd>
            </div>

            <div v-if="inspected">
              <dt class="text-[11px] text-muted-foreground">表单与数字签名</dt>
              <dd class="mt-0.5 text-foreground">
                {{ FORMAT_LABELS[inspected.format] }}
                <span class="text-[12px] text-muted-foreground">
                  · {{ inspected.fields.length }} 个字段
                  <template v-if="inspected.hasSignature">
                    · {{ inspected.signatures?.length || 1 }} 处签名
                  </template>
                </span>
              </dd>
            </div>

            <div v-if="versionInfo?.conformance">
              <dt class="text-[11px] text-muted-foreground">标准合规标识</dt>
              <dd class="mt-0.5 font-medium text-foreground">{{ versionInfo.conformance }}</dd>
            </div>

            <div v-if="versionInfo?.xfaVersion">
              <dt class="text-[11px] text-muted-foreground">XFA 模板版本</dt>
              <dd class="mt-0.5 text-foreground">{{ versionInfo.xfaVersion }}</dd>
            </div>

            <div v-if="versionInfo?.extensions?.length" class="sm:col-span-2">
              <dt class="text-[11px] text-muted-foreground">PDF 扩展级别 (/Extensions)</dt>
              <dd class="mt-1 flex flex-wrap gap-1.5">
                <span
                  v-for="ext in versionInfo.extensions"
                  :key="ext"
                  class="rounded-md border border-foreground/[0.08] bg-card px-2 py-0.5 font-mono text-[11px] text-foreground"
                >
                  {{ ext }}
                </span>
              </dd>
            </div>

            <div class="sm:col-span-2">
              <dt class="text-[11px] text-muted-foreground">文档结构特性</dt>
              <dd class="mt-1.5 flex flex-wrap items-center gap-1.5">
                <span
                  v-for="flag in structureFlags"
                  :key="flag.label"
                  class="inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px]"
                  :class="
                    flag.active
                      ? 'border-primary/25 bg-primary/[0.07] font-medium text-foreground'
                      : 'border-foreground/[0.08] bg-card text-muted-foreground'
                  "
                >
                  <span>{{ flag.label }}</span>
                  <span>
                    {{ flag.active === undefined ? "未知" : flag.active ? "是" : "否" }}
                  </span>
                </span>
                <span
                  v-if="language"
                  class="inline-flex items-center gap-1 rounded-full border border-primary/25 bg-primary/[0.07] px-2 py-0.5 text-[11px] font-medium text-foreground"
                >
                  语言 {{ language }}
                </span>
              </dd>
            </div>
          </dl>
        </section>

        <section class="space-y-2.5">
          <h2 class="text-[11px] font-semibold uppercase tracking-[0.06em] text-muted-foreground">
            生成与文档元数据 (Info 字典)
          </h2>
          <div
            v-if="!hasAnyInfoMeta"
            class="rounded-lg border border-foreground/[0.06] bg-background/60 px-3.5 py-3 text-[12px] text-muted-foreground"
          >
            该文档未声明 Info 元数据。
          </div>
          <dl
            v-else
            class="space-y-3 rounded-lg border border-foreground/[0.06] bg-background/60 p-3.5"
          >
            <div v-if="producer">
              <dt class="text-[11px] text-muted-foreground">生成程序 (Producer)</dt>
              <dd class="mt-0.5 flex items-start justify-between gap-2">
                <span class="min-w-0 flex-1 break-all text-foreground">{{ producer }}</span>
                <button
                  type="button"
                  class="inline-flex shrink-0 items-center gap-1 rounded border border-foreground/[0.08] bg-card px-2 py-0.5 text-[11px] text-muted-foreground transition-colors hover:bg-accent hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring"
                  aria-label="复制生成程序信息"
                  @click="copyText('producer', producer, '生成程序')"
                >
                  <Check v-if="copiedKey === 'producer'" class="size-3 text-emerald-600" />
                  <Copy v-else class="size-3" />
                  <span>{{ copiedKey === "producer" ? "已复制" : "复制" }}</span>
                </button>
              </dd>
            </div>

            <div v-if="creator">
              <dt class="text-[11px] text-muted-foreground">创建工具 (Creator)</dt>
              <dd class="mt-0.5 break-all text-foreground">{{ creator }}</dd>
            </div>

            <div
              v-if="creationDateInfo || modDateInfo"
              class="grid grid-cols-1 gap-3 sm:grid-cols-2"
            >
              <div v-if="creationDateInfo">
                <dt class="text-[11px] text-muted-foreground">创建时间 (CreationDate)</dt>
                <dd class="mt-0.5 text-foreground">
                  <div class="tabular-nums">{{ creationDateInfo.formatted }}</div>
                  <div
                    v-if="creationDateInfo.formatted !== creationDateInfo.raw"
                    class="mt-0.5 break-all font-mono text-[11px] text-muted-foreground"
                  >
                    {{ creationDateInfo.raw }}
                  </div>
                </dd>
              </div>
              <div v-if="modDateInfo">
                <dt class="text-[11px] text-muted-foreground">修改时间 (ModDate)</dt>
                <dd class="mt-0.5 text-foreground">
                  <div class="tabular-nums">{{ modDateInfo.formatted }}</div>
                  <div
                    v-if="modDateInfo.formatted !== modDateInfo.raw"
                    class="mt-0.5 break-all font-mono text-[11px] text-muted-foreground"
                  >
                    {{ modDateInfo.raw }}
                  </div>
                </dd>
              </div>
            </div>

            <div v-if="title">
              <dt class="text-[11px] text-muted-foreground">标题 (Title)</dt>
              <dd class="mt-0.5 break-words text-foreground">{{ title }}</dd>
            </div>

            <div v-if="author || trapped" class="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div v-if="author">
                <dt class="text-[11px] text-muted-foreground">作者 (Author)</dt>
                <dd class="mt-0.5 break-words text-foreground">{{ author }}</dd>
              </div>
              <div v-if="trapped">
                <dt class="text-[11px] text-muted-foreground">陷印 (Trapped)</dt>
                <dd class="mt-0.5 font-mono text-[12px] text-foreground">{{ trapped }}</dd>
              </div>
            </div>

            <div v-if="subject">
              <dt class="text-[11px] text-muted-foreground">主题 (Subject)</dt>
              <dd class="mt-0.5 break-words text-foreground">{{ subject }}</dd>
            </div>

            <div v-if="keywords">
              <dt class="text-[11px] text-muted-foreground">关键词 (Keywords)</dt>
              <dd class="mt-0.5 break-words text-foreground">{{ keywords }}</dd>
            </div>
          </dl>
        </section>

        <section v-if="inspected" class="space-y-2.5">
          <h2 class="text-[11px] font-semibold uppercase tracking-[0.06em] text-muted-foreground">
            文件指纹与工作台能力
          </h2>
          <dl class="space-y-3 rounded-lg border border-foreground/[0.06] bg-background/60 p-3.5">
            <div>
              <dt class="text-[11px] text-muted-foreground">SHA-256</dt>
              <dd class="mt-0.5 flex items-start justify-between gap-2">
                <code
                  class="min-w-0 flex-1 break-all font-mono text-[11.5px] leading-relaxed text-foreground"
                >
                  {{ inspected.sha256 }}
                </code>
                <button
                  type="button"
                  class="inline-flex shrink-0 items-center gap-1 rounded border border-foreground/[0.08] bg-card px-2 py-0.5 text-[11px] text-muted-foreground transition-colors hover:bg-accent hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring"
                  aria-label="复制 SHA-256 指纹"
                  @click="copyText('sha256', inspected.sha256, 'SHA-256 指纹')"
                >
                  <Check v-if="copiedKey === 'sha256'" class="size-3 text-emerald-600" />
                  <Copy v-else class="size-3" />
                  <span>{{ copiedKey === "sha256" ? "已复制" : "复制" }}</span>
                </button>
              </dd>
            </div>

            <div>
              <dt class="text-[11px] text-muted-foreground">工作台能力</dt>
              <dd class="mt-1.5 flex flex-wrap gap-1.5">
                <span
                  v-for="item in capabilityItems"
                  :key="item.label"
                  class="inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px]"
                  :class="
                    item.enabled
                      ? 'border-emerald-600/25 bg-emerald-500/10 font-medium text-emerald-800 dark:border-emerald-400/30 dark:text-emerald-200'
                      : 'border-foreground/[0.08] bg-card text-muted-foreground'
                  "
                >
                  <span>{{ item.label }}</span>
                  <span>{{ item.enabled ? "可用" : "不可用" }}</span>
                </span>
              </dd>
            </div>
          </dl>
        </section>
      </div>
    </DialogContent>
  </Dialog>
</template>
