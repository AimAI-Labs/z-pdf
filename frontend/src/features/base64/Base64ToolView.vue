<script setup lang="ts">
import StatusBadge from "../../components/ui/StatusBadge.vue";
</script>

<template>
  <section class="tool-card">
    <header class="tool-header">
      <h1>本地 PDF ⇄ Base64 工具</h1>
      <StatusBadge tone="ok">纯本地内存处理 · 不上传服务器</StatusBadge>
    </header>
    <p class="desc">
      P1 阶段将在此提供 PDF 二进制与纯 Base64 / Data URL
      的双向本地转换与字节完整性校验，不写浏览器持久存储。
    </p>
  </section>
</template>

<style scoped>
.tool-card {
  padding: 1.25rem;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--surface);
}

.tool-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 0.75rem;
}

.tool-header h1 {
  margin: 0;
  font-size: 1.2rem;
}

.desc {
  margin: 0.75rem 0 0;
  color: var(--text-secondary);
}
</style>
