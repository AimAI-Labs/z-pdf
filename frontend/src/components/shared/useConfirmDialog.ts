import { shallowRef } from "vue";
import type { ButtonVariants } from "@/components/ui/button";

export interface ConfirmDialogState {
  title: string;
  description: string;
  confirmText?: string;
  cancelText?: string;
  confirmVariant?: ButtonVariants["variant"];
  fadeOnly?: boolean;
  accept: () => void;
  cancel?: () => void;
}

export function useConfirmDialog() {
  const confirmation = shallowRef<ConfirmDialogState>();
  let returnFocus: HTMLElement | null = null;

  function openConfirm(options: ConfirmDialogState): void {
    returnFocus =
      window.document.activeElement instanceof HTMLElement ? window.document.activeElement : null;
    confirmation.value = options;
  }

  function closeConfirm(accept: boolean): void {
    const pending = confirmation.value;
    confirmation.value = undefined;
    if (accept) pending?.accept();
    else pending?.cancel?.();
  }

  function handleCloseAutoFocus(event: Event): void {
    event.preventDefault();
    returnFocus?.focus();
    returnFocus = null;
  }

  return {
    confirmation,
    openConfirm,
    closeConfirm,
    handleCloseAutoFocus,
  };
}
