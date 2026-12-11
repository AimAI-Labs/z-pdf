<script setup lang="ts">
import { ChevronDown, ChevronRight, FileCode2, LoaderCircle } from "@lucide/vue";
import { computed, ref } from "vue";
import type { CosEntry, PdfCosNodeResult } from "../api";

defineOptions({ name: "CosEntryRow" });

const props = defineProps<{
  entry: CosEntry;
  ancestors: readonly string[];
  nodes: ReadonlyMap<string, PdfCosNodeResult>;
  loadingRefs: ReadonlySet<string>;
  errors: ReadonlyMap<string, string>;
  depth?: number;
}>();

const emit = defineEmits<{
  "load-node": [objNum: number, genNum: number, includeStream: boolean];
  "inspect-stream": [objNum: number, genNum: number];
}>();

const expanded = ref(false);
const level = computed(() => props.depth ?? 0);

const refKey = computed(() =>
  props.entry.refObjNum !== null
    ? `${props.entry.refObjNum} ${props.entry.refGenNum ?? 0} R`
    : null,
);

const isCycle = computed(() => Boolean(refKey.value && props.ancestors.includes(refKey.value)));
const resolvedNode = computed(() => (refKey.value ? props.nodes.get(refKey.value) : undefined));
const isLoading = computed(() => Boolean(refKey.value && props.loadingRefs.has(refKey.value)));
const loadError = computed(() => (refKey.value ? props.errors.get(refKey.value) : undefined));

const hasChildren = computed(() => {
  if (props.entry.inlineEntries.length > 0) return true;
  if (props.entry.refObjNum !== null && !isCycle.value) return true;
  return false;
});

const childEntries = computed(() => {
  if (props.entry.inlineEntries.length > 0) return props.entry.inlineEntries;
  return resolvedNode.value?.entries ?? [];
});

const nextAncestors = computed(() =>
  refKey.value ? [...props.ancestors, refKey.value] : props.ancestors,
);

const isStreamTarget = computed(
  () =>
    resolvedNode.value?.type === "STREAM" ||
    props.entry.summary.includes("<<stream") ||
    props.entry.valueType === "STREAM",
);

function toggleExpand() {
  if (!hasChildren.value) return;
  expanded.value = !expanded.value;
  if (expanded.value && props.entry.refObjNum !== null && !resolvedNode.value && !isLoading.value) {
    emit("load-node", props.entry.refObjNum, props.entry.refGenNum ?? 0, false);
  }
}
</script>

<template>
  <div class="grid">
    <div
      class="flex items-start gap-1 rounded px-1.5 py-1 text-[11px] hover:bg-muted/50"
      :style="{ paddingLeft: `${6 + level * 14}px` }"
    >
      <button
        v-if="hasChildren"
        type="button"
        class="mt-0.5 inline-flex size-4 shrink-0 items-center justify-center rounded text-muted-foreground hover:bg-muted hover:text-foreground"
        :aria-expanded="expanded"
        @click="toggleExpand"
      >
        <LoaderCircle v-if="isLoading" class="size-3 animate-spin" />
        <ChevronDown v-else-if="expanded" class="size-3" />
        <ChevronRight v-else class="size-3" />
      </button>
      <span v-else class="inline-block w-4 shrink-0" aria-hidden="true" />

      <div class="min-w-0 flex-1 break-all font-mono leading-relaxed">
        <span class="font-semibold text-foreground">{{ entry.key }}</span>
        <span class="mx-1 text-muted-foreground">:</span>
        <button
          v-if="entry.refObjNum !== null"
          type="button"
          class="text-left text-primary hover:underline"
          :class="{ 'opacity-60': isCycle }"
          @click="toggleExpand"
        >
          {{ entry.summary }}
        </button>
        <span v-else class="text-muted-foreground">{{ entry.summary }}</span>

        <span
          v-if="isCycle"
          class="ml-1.5 rounded bg-amber-500/15 px-1 py-0.5 text-[10px] text-amber-800 dark:text-amber-200"
        >
          循环引用
        </span>
      </div>

      <button
        v-if="entry.refObjNum !== null && isStreamTarget"
        type="button"
        class="inline-flex shrink-0 items-center gap-0.5 rounded border border-foreground/[0.1] bg-background px-1.5 py-0.5 text-[10px] text-primary hover:bg-primary/[0.08]"
        title="加载并查看该流对象的内容"
        @click="emit('inspect-stream', entry.refObjNum, entry.refGenNum ?? 0)"
      >
        <FileCode2 class="size-2.5" />
        流内容
      </button>
    </div>

    <p
      v-if="expanded && loadError"
      class="py-1 text-[10px] text-destructive"
      :style="{ paddingLeft: `${26 + level * 14}px` }"
    >
      {{ loadError }}
    </p>

    <template v-if="expanded && childEntries.length > 0">
      <CosEntryRow
        v-for="(child, idx) in childEntries"
        :key="`${child.key}-${child.refLabel ?? idx}`"
        :entry="child"
        :ancestors="nextAncestors"
        :nodes="nodes"
        :loading-refs="loadingRefs"
        :errors="errors"
        :depth="level + 1"
        @load-node="(n, g, s) => emit('load-node', n, g, s)"
        @inspect-stream="(n, g) => emit('inspect-stream', n, g)"
      />
    </template>
    <p
      v-else-if="expanded && resolvedNode && childEntries.length === 0 && !isLoading"
      class="py-0.5 font-mono text-[10px] text-muted-foreground"
      :style="{ paddingLeft: `${26 + level * 14}px` }"
    >
      ({{ resolvedNode.type }} 无下级键)
    </p>
  </div>
</template>
