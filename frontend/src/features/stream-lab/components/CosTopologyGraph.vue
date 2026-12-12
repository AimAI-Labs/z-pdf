<script setup lang="ts">
import { RotateCcw } from "@lucide/vue";
import { computed, ref, useTemplateRef, watch } from "vue";
import type { CosGraphNode, PdfStructureDocument } from "../engine/pdfStructureModel";

const props = defineProps<{
  doc: PdfStructureDocument;
  selectedSegmentId: string;
}>();

const emit = defineEmits<{
  "select-segment": [segmentId: string];
}>();

const VIEWBOX_W = 545;
const VIEWBOX_H = 340;
const NODE_W = 124;
const NODE_H = 44;
const PADDING = 8;

interface NodePoint {
  x: number;
  y: number;
}

interface ActiveDrag {
  nodeId: string;
  segmentId: string;
  pointerId: number;
  grabOffsetX: number;
  grabOffsetY: number;
  startClientX: number;
  startClientY: number;
  moved: boolean;
}

const svgRef = useTemplateRef<SVGSVGElement>("svgRef");
const nodePositions = ref<Record<string, NodePoint>>({});
const renderOrder = ref<string[]>([]);
const hasCustomLayout = ref(false);
const draggingNodeId = ref<string | null>(null);
let activeDrag: ActiveDrag | null = null;

function resetLayout() {
  const nextPositions: Record<string, NodePoint> = {};
  const order: string[] = [];
  for (const node of props.doc.nodes) {
    nextPositions[node.id] = { x: node.x, y: node.y };
    order.push(node.id);
  }
  nodePositions.value = nextPositions;
  renderOrder.value = order;
  hasCustomLayout.value = false;
  draggingNodeId.value = null;
  activeDrag = null;
}

watch(() => props.doc.mode, resetLayout, { immediate: true });

const orderedNodes = computed<CosGraphNode[]>(() => {
  const byId = new Map(props.doc.nodes.map((node) => [node.id, node]));
  const result: CosGraphNode[] = [];
  for (const id of renderOrder.value) {
    const node = byId.get(id);
    if (node) result.push(node);
  }
  return result;
});

function getNodePos(node: CosGraphNode): NodePoint {
  return nodePositions.value[node.id] ?? { x: node.x, y: node.y };
}

function clamp(val: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, val));
}

function clientToSvg(clientX: number, clientY: number): NodePoint {
  const svg = svgRef.value;
  if (!svg) return { x: 0, y: 0 };
  const ctm = svg.getScreenCTM();
  if (ctm) {
    const pt = new DOMPoint(clientX, clientY).matrixTransform(ctm.inverse());
    return { x: pt.x, y: pt.y };
  }
  const rect = svg.getBoundingClientRect();
  if (rect.width <= 0 || rect.height <= 0) return { x: 0, y: 0 };
  return {
    x: ((clientX - rect.left) / rect.width) * VIEWBOX_W,
    y: ((clientY - rect.top) / rect.height) * VIEWBOX_H,
  };
}

function bringToFront(nodeId: string) {
  renderOrder.value = [...renderOrder.value.filter((id) => id !== nodeId), nodeId];
}

function onNodePointerDown(node: CosGraphNode, event: PointerEvent) {
  if (event.button !== 0) return;
  const pos = getNodePos(node);
  const svgPt = clientToSvg(event.clientX, event.clientY);
  activeDrag = {
    nodeId: node.id,
    segmentId: node.segmentId,
    pointerId: event.pointerId,
    grabOffsetX: svgPt.x - pos.x,
    grabOffsetY: svgPt.y - pos.y,
    startClientX: event.clientX,
    startClientY: event.clientY,
    moved: false,
  };
  draggingNodeId.value = node.id;
  bringToFront(node.id);
  const target = event.currentTarget as Element | null;
  target?.setPointerCapture(event.pointerId);
}

function onNodePointerMove(node: CosGraphNode, event: PointerEvent) {
  if (!activeDrag || activeDrag.nodeId !== node.id || activeDrag.pointerId !== event.pointerId) {
    return;
  }
  if (!activeDrag.moved) {
    const dist = Math.hypot(
      event.clientX - activeDrag.startClientX,
      event.clientY - activeDrag.startClientY,
    );
    if (dist < 4) return;
    activeDrag.moved = true;
    hasCustomLayout.value = true;
  }

  const svgPt = clientToSvg(event.clientX, event.clientY);
  const nextX = clamp(svgPt.x - activeDrag.grabOffsetX, PADDING, VIEWBOX_W - NODE_W - PADDING);
  const nextY = clamp(svgPt.y - activeDrag.grabOffsetY, PADDING, VIEWBOX_H - NODE_H - PADDING);
  nodePositions.value = {
    ...nodePositions.value,
    [node.id]: { x: nextX, y: nextY },
  };
}

function finishDrag(event: PointerEvent, selectTargetSegment?: string) {
  const target = event.currentTarget as Element | null;
  if (target && target.hasPointerCapture(event.pointerId)) {
    target.releasePointerCapture(event.pointerId);
  }
  activeDrag = null;
  draggingNodeId.value = null;
  if (selectTargetSegment) {
    emit("select-segment", selectTargetSegment);
  }
}

function onNodePointerUp(node: CosGraphNode, event: PointerEvent) {
  if (!activeDrag || activeDrag.nodeId !== node.id || activeDrag.pointerId !== event.pointerId) {
    return;
  }
  finishDrag(event, node.segmentId);
}

function onNodePointerCancel(event: PointerEvent) {
  finishDrag(event);
}

function nudgeNode(node: CosGraphNode, dx: number, dy: number) {
  const pos = getNodePos(node);
  const nextX = clamp(pos.x + dx, PADDING, VIEWBOX_W - NODE_W - PADDING);
  const nextY = clamp(pos.y + dy, PADDING, VIEWBOX_H - NODE_H - PADDING);
  if (nextX === pos.x && nextY === pos.y) return;
  hasCustomLayout.value = true;
  bringToFront(node.id);
  nodePositions.value = {
    ...nodePositions.value,
    [node.id]: { x: nextX, y: nextY },
  };
}

function computeEdgeGeometry(fromId: string, toId: string) {
  const fromNode = props.doc.nodes.find((n) => n.id === fromId);
  const toNode = props.doc.nodes.find((n) => n.id === toId);
  if (!fromNode || !toNode) return null;

  const p1 = getNodePos(fromNode);
  const p2 = getNodePos(toNode);
  const c1x = p1.x + NODE_W / 2;
  const c1y = p1.y + NODE_H / 2;
  const c2x = p2.x + NODE_W / 2;
  const c2y = p2.y + NODE_H / 2;
  const dx = c2x - c1x;
  const dy = c2y - c1y;

  if (Math.hypot(dx, dy) < 28) return null;

  const halfWStart = NODE_W / 2 + 2;
  const halfHStart = NODE_H / 2 + 2;
  const halfWEnd = NODE_W / 2 + 4;
  const halfHEnd = NODE_H / 2 + 4;

  const tStart = Math.min(
    dx !== 0 ? halfWStart / Math.abs(dx) : Number.POSITIVE_INFINITY,
    dy !== 0 ? halfHStart / Math.abs(dy) : Number.POSITIVE_INFINITY,
  );
  const tEnd = Math.min(
    dx !== 0 ? halfWEnd / Math.abs(dx) : Number.POSITIVE_INFINITY,
    dy !== 0 ? halfHEnd / Math.abs(dy) : Number.POSITIVE_INFINITY,
  );

  if (tStart + tEnd >= 1) return null;

  const x1 = c1x + dx * tStart;
  const y1 = c1y + dy * tStart;
  const x2 = c2x - dx * tEnd;
  const y2 = c2y - dy * tEnd;

  return {
    x1,
    y1,
    x2,
    y2,
    midX: (x1 + x2) / 2,
    midY: (y1 + y2) / 2,
  };
}

function nodeBoxClasses(node: CosGraphNode, selected: boolean): string {
  if (selected) {
    return "fill-primary/10 stroke-primary stroke-[2]";
  }
  if (node.role === "superseded") {
    return "fill-muted/70 stroke-muted-foreground/35 stroke-1";
  }
  if (node.revision === 2) {
    return "fill-card stroke-foreground/45 stroke-[1.5]";
  }
  return "fill-card stroke-foreground/25 stroke-[1.25]";
}
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col gap-2">
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="flex flex-wrap items-baseline gap-2">
        <h2 class="font-display text-[14px] font-semibold tracking-[-0.015em] text-foreground">
          COS 对象引用拓扑图
        </h2>
        <span class="text-[11px] text-muted-foreground">
          {{ doc.mode === "incremental" ? "展示 Rev 2 增量覆盖 3 0 obj · " : "" }}可拖拽节点调整布局
        </span>
      </div>

      <button
        v-if="hasCustomLayout"
        type="button"
        class="inline-flex items-center gap-1 text-[11px] font-semibold text-primary hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
        @click="resetLayout"
      >
        <RotateCcw class="size-3" aria-hidden="true" />
        重置布局
      </button>
    </div>

    <div
      class="flex min-h-0 flex-1 items-center justify-center overflow-hidden rounded-md bg-background/70 p-2 dark:bg-[#141416]"
    >
      <svg
        ref="svgRef"
        role="img"
        :aria-label="
          doc.mode === 'incremental'
            ? 'PDF 增量更新 COS 对象可拖拽拓扑图'
            : 'PDF 标准结构 COS 对象可拖拽拓扑图'
        "
        :viewBox="`0 0 ${VIEWBOX_W} ${VIEWBOX_H}`"
        preserveAspectRatio="xMidYMid meet"
        class="h-full max-h-full w-full select-none"
      >
        <defs>
          <marker
            id="cos-arrow"
            viewBox="0 0 10 10"
            refX="8"
            refY="5"
            markerWidth="6"
            markerHeight="6"
            orient="auto-start-reverse"
          >
            <path d="M 0 1.5 L 9 5 L 0 8.5 z" class="fill-muted-foreground/70" />
          </marker>
        </defs>

        <!-- 动态贴边有向连线 -->
        <g v-for="(edge, idx) in doc.edges" :key="idx" class="pointer-events-none">
          <template v-for="geom in [computeEdgeGeometry(edge.from, edge.to)]" :key="idx">
            <template v-if="geom">
              <line
                :x1="geom.x1"
                :y1="geom.y1"
                :x2="geom.x2"
                :y2="geom.y2"
                class="stroke-muted-foreground/45"
                stroke-width="1.35"
                :stroke-dasharray="edge.dashed ? '4 3' : undefined"
                marker-end="url(#cos-arrow)"
              />
              <text
                :x="geom.midX"
                :y="geom.midY - 3"
                text-anchor="middle"
                style="paint-order: stroke"
                stroke-width="3.5"
                stroke-linejoin="round"
                class="fill-muted-foreground stroke-background text-[10px] font-normal dark:stroke-[#141416]"
              >
                {{ edge.label }}
              </text>
            </template>
          </template>
        </g>

        <!-- 可自由拖动与键盘微调的节点卡片 -->
        <g
          v-for="node in orderedNodes"
          :key="node.id"
          style="touch-action: none"
          :class="draggingNodeId === node.id ? 'cursor-grabbing' : 'cursor-grab'"
          tabindex="0"
          role="button"
          :aria-label="`对象 ${node.label} ${node.sublabel}，按回车定位或用方向键调整位置`"
          @pointerdown="onNodePointerDown(node, $event)"
          @pointermove="onNodePointerMove(node, $event)"
          @pointerup="onNodePointerUp(node, $event)"
          @pointercancel="onNodePointerCancel"
          @keydown.enter.prevent="emit('select-segment', node.segmentId)"
          @keydown.space.prevent="emit('select-segment', node.segmentId)"
          @keydown.up.prevent="nudgeNode(node, 0, -12)"
          @keydown.down.prevent="nudgeNode(node, 0, 12)"
          @keydown.left.prevent="nudgeNode(node, -12, 0)"
          @keydown.right.prevent="nudgeNode(node, 12, 0)"
        >
          <rect
            :x="getNodePos(node).x"
            :y="getNodePos(node).y"
            :width="NODE_W"
            :height="NODE_H"
            rx="8"
            :stroke-dasharray="node.role === 'superseded' ? '4 3' : undefined"
            :class="nodeBoxClasses(node, node.segmentId === selectedSegmentId)"
          />
          <text
            :x="getNodePos(node).x + NODE_W / 2"
            :y="getNodePos(node).y + 18"
            text-anchor="middle"
            class="text-[11px] font-semibold"
            :class="node.segmentId === selectedSegmentId ? 'fill-primary' : 'fill-foreground'"
          >
            {{ node.label }}
          </text>
          <text
            :x="getNodePos(node).x + NODE_W / 2"
            :y="getNodePos(node).y + 33"
            text-anchor="middle"
            class="fill-muted-foreground text-[10px]"
          >
            {{ node.sublabel }}
          </text>
        </g>
      </svg>
    </div>
  </div>
</template>
