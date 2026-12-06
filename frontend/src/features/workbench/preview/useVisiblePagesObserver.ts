import { onBeforeUnmount, shallowRef, watch, type ComponentPublicInstance, type Ref } from "vue";

export interface VisiblePagesObserverOptions {
  rootMargin: string;
  datasetKey: string;
  onChange?: (visiblePages: Set<number>) => void;
}

export function useVisiblePagesObserver<T extends HTMLElement = HTMLElement>(
  scrollContainer: Ref<HTMLElement | null>,
  options: VisiblePagesObserverOptions,
) {
  const visiblePages = shallowRef(new Set<number>());
  const elements = new Map<number, T>();
  let observer: IntersectionObserver | undefined;

  function setSlotElement(pageNumber: number, el: Element | ComponentPublicInstance | null): void {
    const previous = elements.get(pageNumber);
    if (previous && previous !== el) {
      observer?.unobserve(previous);
      elements.delete(pageNumber);
    }
    if (el instanceof HTMLElement) {
      const typed = el as T;
      elements.set(pageNumber, typed);
      observer?.observe(typed);
    }
  }

  function resetVisiblePages(): void {
    visiblePages.value = new Set();
  }

  watch(
    scrollContainer,
    (element, _, onCleanup) => {
      if (!element) {
        observer?.disconnect();
        observer = undefined;
        visiblePages.value = new Set();
        return;
      }

      const nextObserver = new IntersectionObserver(
        (entries) => {
          let changed = false;
          const next = new Set(visiblePages.value);
          for (const entry of entries) {
            const raw = (entry.target as HTMLElement).dataset[options.datasetKey];
            const pageNum = Number(raw);
            if (!Number.isInteger(pageNum) || pageNum < 1) continue;
            if (entry.isIntersecting) {
              if (!next.has(pageNum)) {
                next.add(pageNum);
                changed = true;
              }
            } else if (next.delete(pageNum)) {
              changed = true;
            }
          }
          if (changed) {
            visiblePages.value = next;
            options.onChange?.(next);
          }
        },
        { root: element, rootMargin: options.rootMargin },
      );

      observer = nextObserver;
      for (const el of elements.values()) {
        nextObserver.observe(el);
      }

      onCleanup(() => {
        nextObserver.disconnect();
        if (observer === nextObserver) observer = undefined;
      });
    },
    { flush: "post" },
  );

  onBeforeUnmount(() => {
    observer?.disconnect();
    observer = undefined;
    elements.clear();
  });

  return {
    visiblePages,
    elements,
    setSlotElement,
    resetVisiblePages,
  };
}
