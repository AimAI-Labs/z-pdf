<script setup lang="ts">
import { Code2, ListTree, RefreshCw, SlidersHorizontal } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import InfoNotice from "@/components/ui/InfoNotice.vue";
import { Button } from "@/components/ui/button";
import { formatBytes } from "@/lib/format";
import type { PdfXfaResult, XfaBindingChange, XfaEntry, XfaTemplateField } from "../api";
import CopyCodePopover from "../components/CopyCodePopover.vue";
import { buildXfaSnippets } from "../fields/codeGenTools";
import XfaEntriesTab from "./XfaEntriesTab.vue";
import XfaTemplateBindingsTab from "./XfaTemplateBindingsTab.vue";
import XfaXmlViewerTab, { type XfaXmlSourceOption } from "./XfaXmlViewerTab.vue";

const props = defineProps<{
  xfa?: PdfXfaResult;
  loading: boolean;
  error: string;
  filename: string;
  active: boolean;
  dynamicXfa?: boolean;
  canEditTemplate?: boolean;
  editDisabledReason?: string;
  busy?: boolean;
  bindingDraft: ReadonlyMap<string, XfaBindingChange>;
  selectedTemplateNodePath?: string | null;
  locatingPath?: string;
  locatedField?: { path: string; page: number };
}>();

const emit = defineEmits<{
  retry: [];
  locate: [XfaEntry];
  "locate-template": [XfaTemplateField];
  "select-template": [nodePath: string | null];
  "update-binding": [nodePath: string, change: XfaBindingChange | undefined];
  "reset-bindings": [];
  "apply-bindings": [exportAfter: boolean];
}>();

const mode = ref<"bindings" | "entries" | "xml">("entries");

const templateFields = computed(() => props.xfa?.templateFields ?? []);
const hasTemplateFields = computed(() => templateFields.value.length > 0);
const xfaSnippets = computed(() => (props.xfa ? buildXfaSnippets(props.xfa, props.filename) : []));

const sourceOptions = computed<XfaXmlSourceOption[]>(() => {
  const data = props.xfa;
  if (!data) return [];
  const options: XfaXmlSourceOption[] = [];
  if (data.dataXml) {
    const rootLabel = data.dataRoot ? `<${data.dataRoot}>` : "<xfa:data>";
    options.push({
      value: "data",
      label: `业务数据 (${rootLabel})`,
      xml: data.dataXml,
      truncated: data.dataXmlTruncated,
      fileSuffix: "xfa-data",
    });
  }
  data.packets.forEach((packet, index) => {
    const safeSuffix = packet.name
      .toLowerCase()
      .replace(/[^a-z0-9_-]+/g, "-")
      .replace(/^-+|-+$/g, "");
    options.push({
      value: `packet:${index}`,
      label: `${packet.name} · ${formatBytes(packet.byteLength)}`,
      xml: packet.xml,
      truncated: packet.truncated,
      fileSuffix: `xfa-${safeSuffix || `packet-${index}`}`,
    });
  });
  return options;
});

watch(
  () => props.xfa,
  (next) => {
    if (!next) return;
    const templateCount = next.templateFields?.length ?? 0;
    if (props.dynamicXfa && templateCount > 0) {
      mode.value = "bindings";
    } else if (next.entries.length > 0) {
      mode.value = "entries";
    } else if (templateCount > 0) {
      mode.value = "bindings";
    } else {
      mode.value = "xml";
    }
  },
  { immediate: true },
);

watch(
  () => props.selectedTemplateNodePath,
  (nodePath) => {
    if (nodePath && mode.value !== "bindings") {
      mode.value = "bindings";
    }
  },
);
</script>

<template>
  <div class="min-w-0 space-y-3">
    <InfoNotice tone="neutral">
      {{
        dynamicXfa
          ? "支持像 LiveCycle Designer ES2 一样查看和编辑模板字段绑定与默认值，并导出为新的 PDF 模板。"
          : "XFA 数据流字段为只读，可查看模板字段绑定关系、结构化业务数据与原始分包 XML。"
      }}
    </InfoNotice>

    <p
      v-if="loading"
      class="rounded-md border border-foreground/[0.08] bg-background px-3 py-6 text-center text-[12px] text-muted-foreground"
      role="status"
    >
      正在解析原始 XFA XML 数据…
    </p>

    <div v-else-if="error" class="space-y-2">
      <InfoNotice tone="danger" :description="error" />
      <Button type="button" variant="outline" size="xs" @click="emit('retry')">
        <RefreshCw class="size-3" />
        重试解析
      </Button>
    </div>

    <InfoNotice
      v-else-if="xfa && !xfa.present"
      tone="neutral"
      description="当前文档未包含可读取的 XFA 数据流。"
    />

    <template v-else-if="xfa">
      <div class="flex flex-wrap items-center gap-1.5">
        <Button
          v-if="hasTemplateFields || xfa.templateEditable"
          type="button"
          size="xs"
          :variant="mode === 'bindings' ? 'default' : 'outline'"
          @click="mode = 'bindings'"
        >
          <SlidersHorizontal class="size-3.5" />
          模板绑定 ({{ templateFields.length }})
        </Button>
        <Button
          type="button"
          size="xs"
          :variant="mode === 'entries' ? 'default' : 'outline'"
          @click="mode = 'entries'"
        >
          <ListTree class="size-3.5" />
          结构化数据 ({{ xfa.entries.length }})
        </Button>
        <Button
          type="button"
          size="xs"
          :variant="mode === 'xml' ? 'default' : 'outline'"
          @click="mode = 'xml'"
        >
          <Code2 class="size-3.5" />
          原始 XML ({{ sourceOptions.length }})
        </Button>
        <CopyCodePopover
          v-if="xfaSnippets.length > 0"
          :items="xfaSnippets"
          label="导出契约"
          class="ml-auto"
        />
      </div>

      <XfaTemplateBindingsTab
        v-if="mode === 'bindings'"
        :xfa="xfa"
        :can-edit-template="canEditTemplate"
        :edit-disabled-reason="editDisabledReason"
        :busy="busy"
        :binding-draft="bindingDraft"
        :selected-template-node-path="selectedTemplateNodePath"
        :locating-path="locatingPath"
        @locate-template="emit('locate-template', $event)"
        @select-template="emit('select-template', $event)"
        @update-binding="(path, change) => emit('update-binding', path, change)"
        @reset-bindings="emit('reset-bindings')"
        @apply-bindings="emit('apply-bindings', $event)"
      />

      <XfaEntriesTab
        v-else-if="mode === 'entries'"
        :xfa="xfa"
        :locating-path="locatingPath"
        :located-field="locatedField"
        @locate="emit('locate', $event)"
      />

      <XfaXmlViewerTab
        v-else
        :xfa="xfa"
        :filename="filename"
        :active="active"
        :source-options="sourceOptions"
      />
    </template>
  </div>
</template>
