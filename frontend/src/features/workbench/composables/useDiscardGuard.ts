import { onBeforeUnmount, watch, type Ref } from "vue";
import { onBeforeRouteLeave } from "vue-router";
import type { ConfirmDialogState } from "@/components/shared/useConfirmDialog";

export interface UseDiscardGuardOptions {
  dirty: Ref<boolean>;
  blocked: Ref<boolean>;
  openConfirm: (options: ConfirmDialogState) => void;
}

export function useDiscardGuard(options: UseDiscardGuardOptions) {
  function askDiscard(
    title: string,
    description: string,
    accept: () => void,
    cancel?: () => void,
  ): void {
    if (!options.dirty.value) {
      accept();
      return;
    }
    options.openConfirm({
      title,
      description,
      confirmText: "确认放弃",
      cancelText: "继续编辑",
      accept,
      cancel,
    });
  }

  function beforeWrite(apply: () => Promise<void>, proceed: () => void) {
    if (options.blocked.value) return;
    if (!options.dirty.value) {
      proceed();
      return;
    }
    options.openConfirm({
      title: "当前文档还有未应用的修改",
      description: "先应用修改再继续，或放弃草稿并使用当前 PDF。取消可返回编辑。",
      confirmText: "先应用再继续",
      cancelText: "取消",
      alternative: { label: "放弃并继续", run: proceed },
      accept: async () => {
        await apply();
        if (!options.dirty.value && !options.blocked.value) proceed();
      },
    });
  }

  function beforeUnload(event: BeforeUnloadEvent): void {
    event.preventDefault();
    event.returnValue = "";
  }

  watch(options.dirty, (value) => {
    if (value) window.addEventListener("beforeunload", beforeUnload);
    else window.removeEventListener("beforeunload", beforeUnload);
  });

  onBeforeRouteLeave(() => {
    if (options.blocked.value) return false;
    if (!options.dirty.value) return true;
    return new Promise<boolean>((resolve) => {
      askDiscard(
        "放弃未应用的修改？",
        "离开当前工作台后，未应用的字段草稿将被清空。",
        () => resolve(true),
        () => resolve(false),
      );
    });
  });

  onBeforeUnmount(() => {
    window.removeEventListener("beforeunload", beforeUnload);
  });

  return { askDiscard, beforeWrite };
}
