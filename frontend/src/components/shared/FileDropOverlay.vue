<script setup lang="ts">
import { Upload } from "@lucide/vue";

defineProps<{
  visible: boolean;
  title: string;
  description: string;
  compact?: boolean;
}>();
</script>

<template>
  <div
    v-if="visible"
    class="apple-frosted pointer-events-none absolute inset-0 z-30 flex flex-col items-center justify-center p-6"
    aria-hidden="true"
  >
    <div
      :class="[
        'flex flex-col items-center gap-3 rounded-lg border-2 border-dashed border-primary bg-card/95 text-center',
        compact ? 'px-8 py-7' : 'px-10 py-8',
      ]"
    >
      <div
        :class="[
          'flex items-center justify-center rounded-full bg-primary/10',
          compact ? 'size-11' : 'size-12',
        ]"
      >
        <Upload :class="[compact ? 'size-5' : 'size-6', 'text-primary']" />
      </div>
      <p
        :class="[
          'font-semibold text-foreground',
          compact ? 'text-[15px] tracking-[-0.016em]' : 'text-[17px] tracking-[-0.018em]',
        ]"
      >
        {{ title }}
      </p>
      <p :class="[compact ? 'text-[12px]' : 'text-[13px]', 'text-muted-foreground']">
        {{ description }}
      </p>
    </div>
  </div>
</template>
