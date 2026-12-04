<script setup lang="ts">
import { onMounted, ref } from "vue";
import { TabsContent, TabsList, TabsRoot, TabsTrigger } from "reka-ui";
import StatusBadge from "../../components/ui/StatusBadge.vue";

interface SystemHealth {
  status: string;
  service: string;
  timestamp: string;
  features: {
    writeEnabled: boolean;
    signingEnabled: boolean;
  };
}

const health = ref<SystemHealth | null>(null);
const healthError = ref<string | null>(null);

async function loadHealth() {
  healthError.value = null;
  try {
    const response = await fetch("/api/v1/system/health", {
      headers: { Accept: "application/json" },
    });
    if (!response.ok) {
      throw new Error(`HTTP ${response.status}`);
    }
    health.value = (await response.json()) as SystemHealth;
  } catch (error) {
    health.value = null;
    healthError.value = error instanceof Error ? error.message : "连接失败";
  }
}

onMounted(() => {
  void loadHealth();
});
</script>

<template>
  <section class="workbench-shell">
    <header class="panel-header">
      <div>
        <h1>ZPDF 工作台</h1>
        <p class="subtitle">单仓库 · 单 JAR · 离线同源 PDF.js v6.5.438 · AcroForm 版本化回填骨架</p>
      </div>
      <div class="status-group">
        <StatusBadge v-if="health" tone="ok">后端已联通 ({{ health.status }})</StatusBadge>
        <StatusBadge v-else-if="healthError" tone="warn"
          >后端未连接 ({{ healthError }})</StatusBadge
        >
        <StatusBadge v-else>检查后端状态…</StatusBadge>
        <button type="button" class="btn-secondary" @click="loadHealth">刷新状态</button>
      </div>
    </header>

    <TabsRoot default-value="overview" class="tabs-root">
      <TabsList class="tabs-list" aria-label="工作台视图切换">
        <TabsTrigger value="overview" class="tabs-trigger">文档与版本</TabsTrigger>
        <TabsTrigger value="fields" class="tabs-trigger">字段工作区</TabsTrigger>
        <TabsTrigger value="signing" class="tabs-trigger">签章状态</TabsTrigger>
      </TabsList>

      <TabsContent value="overview" class="tabs-content">
        <p>P1 阶段将在此接入文档上传、版本列表、离线 PDF.js 预览与坐标覆盖层。</p>
      </TabsContent>
      <TabsContent value="fields" class="tabs-content">
        <p>P1 阶段将在此接入 AcroForm 字段草稿、类型校验与 409 版本冲突对比。</p>
      </TabsContent>
      <TabsContent value="signing" class="tabs-content">
        <p>
          当前签章开关：
          <strong>{{
            health?.features.signingEnabled ? "已启用" : "默认关闭（待 P2 联调）"
          }}</strong>
        </p>
      </TabsContent>
    </TabsRoot>
  </section>
</template>

<style scoped>
.workbench-shell {
  display: flex;
  flex-direction: column;
  gap: 1.25rem;
}

.panel-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 1rem;
  padding: 1.25rem;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--surface);
}

.panel-header h1 {
  margin: 0;
  font-size: 1.25rem;
}

.subtitle {
  margin: 0.35rem 0 0;
  color: var(--text-secondary);
  font-size: 0.9rem;
}

.status-group {
  display: flex;
  align-items: center;
  gap: 0.75rem;
}

.btn-secondary {
  padding: 0.4rem 0.75rem;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: var(--surface);
  color: var(--text-primary);
  cursor: pointer;
}

.tabs-root {
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--surface);
  overflow: hidden;
}

.tabs-list {
  display: flex;
  gap: 0.25rem;
  padding: 0.5rem 0.75rem 0;
  border-bottom: 1px solid var(--border);
  background: var(--surface-subtle);
}

.tabs-trigger {
  padding: 0.55rem 0.9rem;
  border: none;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: var(--text-secondary);
  font-size: 0.9rem;
  cursor: pointer;
}

.tabs-trigger[data-state="active"] {
  border-bottom-color: var(--accent);
  color: var(--text-primary);
  font-weight: 600;
}

.tabs-content {
  padding: 1.25rem;
  color: var(--text-secondary);
}
</style>
