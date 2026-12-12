<script setup lang="ts">
import { ChevronRight, Code2, FileCode2, LoaderCircle } from "@lucide/vue";
import { computed, ref } from "vue";
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from "@/components/ui/collapsible";
import type { CosEntry, PdfCosNodeResult } from "../api";

defineOptions({ name: "CosEntryRow" });

const props = defineProps<{
  entry: CosEntry;
  ancestors: readonly string[];
  nodes: ReadonlyMap<string, PdfCosNodeResult>;
  loadingRefs: ReadonlySet<string>;
  errors: ReadonlyMap<string, string>;
  depth?: number;
  roleTag?: string;
  sourceObjRef?: string;
}>();

const emit = defineEmits<{
  "load-node": [objNum: number, genNum: number, includeStream: boolean];
  "inspect-stream": [objNum: number, genNum: number];
  "locate-raw": [objRef: string];
}>();

const expanded = ref(false);
const level = computed(() => props.depth ?? 0);

const refKey = computed(() =>
  props.entry.refObjNum !== null
    ? `${props.entry.refObjNum} ${props.entry.refGenNum ?? 0} R`
    : null,
);
const jumpObjRef = computed(() => refKey.value ?? props.sourceObjRef ?? null);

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

function setExpanded(open: boolean) {
  if (!hasChildren.value) return;
  expanded.value = open;
  if (open && props.entry.refObjNum !== null && !resolvedNode.value && !isLoading.value) {
    emit("load-node", props.entry.refObjNum, props.entry.refGenNum ?? 0, false);
  }
}
</script>

<template>
  <Collapsible :open="expanded" class="grid" @update:open="setExpanded">
    <div class="group/cos-row flex rounded-[6px] transition-colors hover:bg-foreground/[0.04]">
      <component
        :is="hasChildren ? CollapsibleTrigger : 'div'"
        class="flex min-w-0 flex-1 items-start gap-1 rounded-[6px] px-1.5 py-1 text-left text-[11px]"
        :class="{
          'cursor-pointer focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring':
            hasChildren,
        }"
        :style="{ paddingLeft: `${6 + level * 14}px` }"
      >
        <span
          class="mt-0.5 inline-flex size-4 shrink-0 items-center justify-center text-muted-foreground"
          aria-hidden="true"
        >
          <ChevronRight
            v-if="hasChildren"
            class="size-3 motion-safe:transition-transform motion-safe:duration-150 motion-safe:ease-out"
            :class="{ 'rotate-90': expanded }"
          />
        </span>

        <span class="min-w-0 flex-1 break-all font-mono leading-relaxed">
          <span class="font-semibold text-foreground">{{ entry.key }}</span>
          <span class="mx-1 text-muted-foreground">:</span>
          <span
            :class="[
              entry.refObjNum === null ? 'text-muted-foreground' : 'text-primary',
              { 'opacity-60': isCycle },
            ]"
          >
            {{ entry.summary }}
          </span>

          <span
            v-if="roleTag"
            class="ml-1.5 rounded-full border border-primary/20 bg-primary/10 px-1.5 py-0.5 font-sans text-[10px] font-medium text-primary"
          >
            {{ roleTag }}
          </span>

          <span
            v-if="isCycle"
            class="ml-1.5 rounded-full border border-amber-600/25 bg-amber-500/10 px-1.5 py-0.5 text-[10px] text-amber-800 dark:text-amber-200"
          >
            循环引用
          </span>
        </span>
      </component>

      <div
        v-if="(entry.refObjNum !== null && isStreamTarget) || jumpObjRef"
        class="mt-1 mr-1.5 flex shrink-0 items-center gap-1 self-start"
      >
        <button
          v-if="jumpObjRef"
          type="button"
          class="inline-flex items-center gap-0.5 rounded-[6px] border border-foreground/[0.1] bg-card px-1.5 py-0.5 text-[10px] text-muted-foreground opacity-0 transition-[color,background-color,opacity,transform] duration-150 ease-out hover:border-primary/30 hover:bg-primary/[0.08] hover:text-primary active:scale-[0.95] group-hover/cos-row:opacity-100 group-focus-within/cos-row:opacity-100 focus-visible:opacity-100 focus-visible:outline-2 focus-visible:outline-ring motion-reduce:active:scale-100 pointer-coarse:opacity-100"
          title="在原始 Content Stream 中定位该对象"
          :aria-label="`在原始 Content Stream 中定位 ${jumpObjRef}`"
          @click="emit('locate-raw', jumpObjRef)"
        >
          <Code2 class="size-2.5" />
          原始流
        </button>

        <button
          v-if="entry.refObjNum !== null && isStreamTarget"
          type="button"
          class="inline-flex items-center gap-0.5 rounded-[6px] border border-foreground/[0.1] bg-card px-1.5 py-0.5 text-[10px] text-primary transition-[background-color,transform] duration-150 ease-out hover:bg-primary/[0.08] active:scale-[0.95] motion-reduce:active:scale-100"
          title="加载并查看该流对象的内容"
          @click="emit('inspect-stream', entry.refObjNum, entry.refGenNum ?? 0)"
        >
          <FileCode2 class="size-2.5" />
          流内容
        </button>
      </div>
    </div>

    <CollapsibleContent
      v-if="hasChildren"
      :inert="!expanded"
      class="duration-150 data-[state=closed]:animation-duration-120 motion-reduce:animate-none!"
    >
      <p
        v-if="loadError"
        class="py-1 text-[10px] text-destructive"
        :style="{ paddingLeft: `${26 + level * 14}px` }"
      >
        {{ loadError }}
      </p>
      <p
        v-else-if="isLoading && childEntries.length === 0"
        class="flex h-[22px] items-center gap-1 text-[10px] text-muted-foreground"
        :style="{ paddingLeft: `${26 + level * 14}px` }"
        role="status"
      >
        <LoaderCircle class="size-3 motion-safe:animate-spin" aria-hidden="true" />
        正在读取对象…
      </p>
      <p
        v-else-if="resolvedNode && childEntries.length === 0"
        class="py-0.5 font-mono text-[10px] text-muted-foreground"
        :style="{ paddingLeft: `${26 + level * 14}px` }"
      >
        ({{ resolvedNode.type }} 无下级键)
      </p>

      <Transition
        enter-active-class="motion-safe:transition-[grid-template-rows,opacity] motion-safe:duration-150 motion-safe:ease-out"
        enter-from-class="motion-safe:grid-rows-[minmax(22px,0fr)]! motion-safe:opacity-0"
      >
        <div v-if="childEntries.length > 0" class="grid grid-rows-[minmax(22px,1fr)]">
          <div class="min-h-0 overflow-clip">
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
              @locate-raw="emit('locate-raw', $event)"
            />
          </div>
        </div>
      </Transition>
    </CollapsibleContent>
  </Collapsible>
</template>
