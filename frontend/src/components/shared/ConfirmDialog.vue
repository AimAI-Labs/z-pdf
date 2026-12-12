<script setup lang="ts">
import {
  AlertDialog,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogTitle,
} from "@/components/ui/alert-dialog";
import { Button } from "@/components/ui/button";
import type { ConfirmDialogState } from "./useConfirmDialog";

defineProps<{
  state: ConfirmDialogState | undefined;
}>();

const emit = defineEmits<{
  resolve: [accept: boolean | "alternative"];
  closeAutoFocus: [event: Event];
}>();
</script>

<template>
  <AlertDialog
    :open="Boolean(state)"
    @update:open="
      (open) => {
        if (!open) emit('resolve', false);
      }
    "
  >
    <AlertDialogContent @close-auto-focus="(event) => emit('closeAutoFocus', event)">
      <div class="space-y-2">
        <AlertDialogTitle class="text-[17px] font-semibold tracking-[-0.018em] text-foreground">
          {{ state?.title }}
        </AlertDialogTitle>
        <AlertDialogDescription
          class="text-[14px] leading-relaxed tracking-[-0.01em] text-muted-foreground"
        >
          {{ state?.description }}
        </AlertDialogDescription>
      </div>
      <div class="flex flex-wrap justify-end gap-2.5">
        <AlertDialogCancel as-child>
          <Button type="button" variant="outline" size="sm">
            {{ state?.cancelText || "取消" }}
          </Button>
        </AlertDialogCancel>
        <Button
          v-if="state?.alternative"
          type="button"
          variant="outline"
          size="sm"
          @click="emit('resolve', 'alternative')"
        >
          {{ state.alternative.label }}
        </Button>
        <Button
          type="button"
          :variant="state?.confirmVariant || 'default'"
          size="sm"
          @click="emit('resolve', true)"
        >
          {{ state?.confirmText || "确认" }}
        </Button>
      </div>
    </AlertDialogContent>
  </AlertDialog>
</template>
