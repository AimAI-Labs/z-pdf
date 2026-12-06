<script setup lang="ts">
import { Check, Copy, Download, WrapText } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import CodePreview from "@/components/ui/CodePreview.vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { useClipboardCopy } from "@/lib/clipboard";
import { triggerTextDownload } from "@/lib/download";
import type { PdfXfaResult } from "../api";
import { useTextLineFilter } from "../inspectors/useTextLineFilter";
import { useXmlFormatter } from "../inspectors/useXmlFormatter";

export interface XfaXmlSourceOption {
  value: string;
  label: string;
  xml: string;
  truncated: boolean;
  fileSuffix: string;
}

const props = defineProps<{
  xfa: PdfXfaResult;
  filename: string;
  active: boolean;
  sourceOptions: readonly XfaXmlSourceOption[];
}>();

const xmlSource = ref("data");
const xmlQuery = ref("");
const onlyMatchingLines = ref(false);
const { copiedKey, copy: copyToClipboard } = useClipboardCopy({
  errorMessage: "复制失败，请手动选中复制。",
});

watch(
  () => props.xfa,
  (next) => {
    xmlQuery.value = "";
    onlyMatchingLines.value = false;
    xmlSource.value = next.dataXml ? "data" : next.packets.length > 0 ? "packet:0" : "data";
  },
  { immediate: true },
);

const activeSource = computed(
  () =>
    props.sourceOptions.find((item) => item.value === xmlSource.value) ?? props.sourceOptions[0],
);

const {
  formattedXml,
  showFormatted,
  formatting,
  toggle: toggleXmlFormat,
} = useXmlFormatter(activeSource);

const displayedXml = computed(() =>
  showFormatted.value ? formattedXml.value : activeSource.value?.xml,
);

const xmlFilterActive = computed(() => onlyMatchingLines.value && Boolean(xmlQuery.value.trim()));
const filterEnabled = computed(() => props.active && xmlFilterActive.value);
const { filtered: filteredXml, filterError } = useTextLineFilter(
  filterEnabled,
  displayedXml,
  xmlQuery,
);

const xmlText = computed(() =>
  xmlFilterActive.value ? (filteredXml.value?.text ?? "") : (displayedXml.value ?? ""),
);

function copyXml() {
  if (!activeSource.value) return;
  void copyToClipboard(
    activeSource.value.xml,
    `xml:${activeSource.value.value}`,
    "已复制 XML 到剪贴板",
  );
}

function downloadXml() {
  const current = activeSource.value;
  if (!current || !current.xml) return;
  const base = props.filename.replace(/\.pdf$/i, "") || "document";
  triggerTextDownload(
    current.xml,
    `${base}-${current.fileSuffix}.xml`,
    "application/xml;charset=utf-8",
  );
}
</script>

<template>
  <div class="flex flex-wrap items-center gap-2">
    <Select v-model="xmlSource" :disabled="sourceOptions.length === 0">
      <SelectTrigger
        class="h-8 min-w-0 flex-1 bg-background text-[12px]"
        aria-label="选择 XFA XML 来源"
      >
        <SelectValue placeholder="选择 XML 分包" />
      </SelectTrigger>
      <SelectContent>
        <SelectItem
          v-for="option in sourceOptions"
          :key="option.value"
          :value="option.value"
          class="text-[12px]"
        >
          {{ option.label }}
        </SelectItem>
      </SelectContent>
    </Select>
  </div>

  <InfoNotice v-if="activeSource?.truncated" tone="warn">
    该 XML 内容超过展示长度上限，已截断尾部内容。
  </InfoNotice>
  <div
    v-if="activeSource?.xml"
    class="flex flex-wrap items-center gap-2 text-[11px] text-muted-foreground"
  >
    <label class="inline-flex items-center gap-1.5">
      <input v-model="onlyMatchingLines" type="checkbox" class="accent-primary" />
      仅显示匹配行
    </label>
    <input
      v-if="onlyMatchingLines"
      v-model="xmlQuery"
      type="search"
      placeholder="筛选 XML 行…"
      aria-label="筛选 XML 行"
      class="h-7 min-w-0 flex-1 rounded-sm border border-input bg-background px-2"
    />
  </div>

  <div v-if="activeSource?.xml" class="flex h-[min(29rem,58vh)] min-h-60 flex-col gap-2">
    <CodePreview
      v-if="active"
      :text="xmlText"
      :title="`原始 XML · ${activeSource.label}`"
      :line-numbers="xmlFilterActive ? filteredXml?.lineNumbers : undefined"
      language="xml"
    >
      <Button
        type="button"
        variant="ghost"
        size="xs"
        :disabled="formatting || activeSource.truncated"
        :aria-pressed="showFormatted"
        @click="toggleXmlFormat"
      >
        <WrapText class="size-3" />
        {{ formatting ? "格式化中…" : showFormatted ? "查看原文" : "格式化" }}
      </Button>
      <Button type="button" variant="ghost" size="xs" @click="copyXml">
        <Check
          v-if="copiedKey === `xml:${activeSource.value}`"
          class="size-3 text-emerald-600 dark:text-emerald-400"
        />
        <Copy v-else class="size-3" />
        复制原文
      </Button>
      <Button type="button" variant="ghost" size="xs" @click="downloadXml">
        <Download class="size-3" />
        下载 .xml
      </Button>
      <span v-if="xmlFilterActive" role="status" class="text-[11px] text-muted-foreground">
        {{
          filterError
            ? "筛选失败"
            : filteredXml
              ? `匹配 ${filteredXml.lineNumbers.length} 行`
              : "正在筛选…"
        }}
      </span>
    </CodePreview>
  </div>
  <InfoNotice v-else tone="neutral" description="所选分包为空。" />
</template>
