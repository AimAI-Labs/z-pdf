<script setup lang="ts">
defineProps<{
  tone?: "ok" | "warn" | "neutral";
}>();
</script>

<template>
  <span class="status-badge" :data-tone="tone ?? 'neutral'">
    <slot />
  </span>
</template>

<style scoped>
.status-badge {
  display: inline-flex;
  align-items: center;
  gap: 0.35rem;
  padding: 0.2rem 0.6rem;
  border-radius: 999px;
  font-size: 0.8125rem;
  font-weight: 500;
  border: 1px solid var(--border);
  background: var(--surface-subtle);
  color: var(--text-secondary);
}

.status-badge[data-tone="ok"] {
  border-color: #bbf7d0;
  background: #f0fdf4;
  color: #166534;
}

.status-badge[data-tone="warn"] {
  border-color: #fde68a;
  background: #fffbeb;
  color: #92400e;
}
</style>
