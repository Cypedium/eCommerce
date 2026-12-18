import { onScopeDispose, ref, watch, type Ref } from "vue";

/** How long typing must pause before a search runs. */
export const SEARCH_DEBOUNCE_MS = 150;

/**
 * A copy of `source` that follows it once it has stopped changing for `delayMs`. A value for which `immediate`
 * holds (such as a cleared search box) is copied at once. The pending timer is dropped with the component.
 */
export const useDebouncedRef = <T>(source: Ref<T>, delayMs: number, immediate: (value: T) => boolean = () => false): Readonly<Ref<T>> => {
  const debounced = ref(source.value) as Ref<T>;
  let timer: ReturnType<typeof setTimeout> | undefined;
  const cancel = () => {
    if (timer !== undefined) clearTimeout(timer);
    timer = undefined;
  };
  watch(source, (value) => {
    cancel();
    if (immediate(value)) {
      debounced.value = value;
      return;
    }
    timer = setTimeout(() => {
      timer = undefined;
      debounced.value = value;
    }, delayMs);
  });
  onScopeDispose(cancel);
  return debounced;
};
