<script setup lang="ts">
import { Check, Monitor, Moon, Sun } from "@lucide/vue";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { computed, nextTick, ref } from "vue";
import { setThemeMode, themeMode, type ThemeMode } from "@/lib/theme";

const OPTIONS = [
  { id: "light", label: "白天", icon: Sun },
  { id: "dark", label: "黑夜", icon: Moon },
  { id: "system", label: "跟随系统", icon: Monitor },
] as const satisfies ReadonlyArray<{ id: ThemeMode; label: string; icon: unknown }>;

const open = ref(false);
const current = computed(
  () => OPTIONS.find((option) => option.id === themeMode.value) ?? OPTIONS[2],
);

async function selectMode(id: ThemeMode, event: MouseEvent) {
  const target = event.currentTarget as HTMLElement | null;
  const rect = target?.getBoundingClientRect();
  const x = event.clientX || (rect ? rect.left + rect.width / 2 : undefined);
  const y = event.clientY || (rect ? rect.top + rect.height / 2 : undefined);

  open.value = false;
  await nextTick();
  setThemeMode(id, x !== undefined && y !== undefined ? { x, y } : undefined);
}
</script>

<template>
  <Popover v-model:open="open">
    <PopoverTrigger as-child>
      <button
        type="button"
        class="apple-frosted-white apple-overlay-shadow inline-flex size-10 items-center justify-center rounded-full border border-foreground/[0.08] text-foreground transition-[color,background-color,transform] duration-150 hover:text-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring active:scale-[0.94] motion-reduce:active:scale-100"
        :aria-label="`切换主题，当前为${current.label}`"
        :title="`切换主题（当前：${current.label}）`"
      >
        <Sun v-if="current.id === 'light'" class="size-[18px]" aria-hidden="true" />
        <Moon v-else-if="current.id === 'dark'" class="size-[18px]" aria-hidden="true" />
        <Monitor v-else class="size-[18px]" aria-hidden="true" />
      </button>
    </PopoverTrigger>

    <PopoverContent
      side="bottom"
      align="end"
      :side-offset="8"
      class="w-44 p-1.5 data-[state=closed]:animate-none"
    >
      <div role="group" aria-label="外观主题">
        <p
          class="px-2.5 pt-1 pb-1.5 text-[11px] font-medium tracking-[-0.01em] text-muted-foreground"
        >
          外观
        </p>
        <button
          v-for="option in OPTIONS"
          :key="option.id"
          type="button"
          :aria-pressed="themeMode === option.id"
          class="flex w-full items-center gap-2 rounded-[7px] px-2.5 py-1.5 text-left text-[13px] text-foreground transition-colors duration-100 hover:bg-accent focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring"
          @click="selectMode(option.id, $event)"
        >
          <component
            :is="option.icon"
            class="size-4 shrink-0 text-muted-foreground"
            aria-hidden="true"
          />
          <span class="flex-1">{{ option.label }}</span>
          <Check
            v-if="themeMode === option.id"
            class="size-3.5 shrink-0 text-primary"
            aria-hidden="true"
          />
        </button>
      </div>
    </PopoverContent>
  </Popover>
</template>
