<script setup lang="ts">
import { ToastProvider } from "reka-ui";
import ToastStack from "./ToastStack.vue";
import { toastManager } from ".";
</script>

<template>
  <ToastProvider
    :toast-manager="toastManager"
    :duration="4000"
    :limit="4"
    swipe-direction="right"
    label="系统通知"
  >
    <ToastStack />
  </ToastProvider>
</template>
