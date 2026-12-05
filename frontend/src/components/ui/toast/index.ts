import { createToastManager } from "reka-ui";

export { default as Toaster } from "./Toaster.vue";

export type ToastTone = "default" | "success" | "error" | "warning" | "info";

export const toastManager = createToastManager();

function show(
  status: ToastTone,
  description: string,
  options?: { title?: string; duration?: number; type?: "foreground" | "background" },
) {
  return toastManager.add({
    title: options?.title,
    description,
    status,
    duration: options?.duration,
    type: options?.type ?? (status === "error" ? "foreground" : "background"),
  });
}

export const toast = {
  message(description: string, title?: string) {
    return show("default", description, { title, duration: 4000 });
  },
  info(description: string, title?: string) {
    return show("info", description, { title, duration: 4000 });
  },
  success(description: string, title?: string) {
    return show("success", description, { title, duration: 4000 });
  },
  warning(description: string, title?: string) {
    return show("warning", description, { title, duration: 5000 });
  },
  error(description: string, title?: string) {
    return show("error", description, { title, duration: 6000, type: "foreground" });
  },
  dismiss(id?: string) {
    toastManager.close(id);
  },
};
