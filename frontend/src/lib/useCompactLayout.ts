import { onBeforeUnmount, ref } from "vue";

export function useCompactLayout() {
  const media = window.matchMedia("(width < 1100px)");
  const compact = ref(media.matches);
  const sync = () => {
    compact.value = media.matches;
  };
  media.addEventListener("change", sync);
  onBeforeUnmount(() => media.removeEventListener("change", sync));
  return compact;
}
