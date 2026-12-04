<script setup lang="ts">
import { RouterLink, RouterView } from "vue-router";
</script>

<template>
  <div class="app-layout">
    <nav class="top-nav" aria-label="主导航">
      <span class="brand">ZPDF Workbench</span>
      <div class="nav-links">
        <RouterLink to="/">文档工作台</RouterLink>
        <RouterLink to="/tools/base64">本地 Base64 工具</RouterLink>
      </div>
    </nav>
    <main class="main-container">
      <RouterView />
    </main>
  </div>
</template>

<style scoped>
.app-layout {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}

.top-nav {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0.75rem 1.5rem;
  border-bottom: 1px solid var(--border);
  background: var(--surface);
}

.brand {
  font-weight: 700;
  color: var(--text-primary);
}

.nav-links {
  display: flex;
  gap: 1rem;
}

.nav-links a {
  color: var(--text-secondary);
  text-decoration: none;
  font-size: 0.925rem;
}

.nav-links a.router-link-active {
  color: var(--accent);
  font-weight: 600;
}

.main-container {
  width: min(1120px, 100%);
  margin: 0 auto;
  padding: 1.5rem;
  box-sizing: border-box;
}
</style>
