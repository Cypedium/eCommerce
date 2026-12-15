import { onBeforeUnmount, onMounted } from "vue";

/** Runs `task` now and then every `intervalMs` while the component is mounted and the tab is visible. */
export const usePolling = (task: () => Promise<void> | void, intervalMs: number): void => {
  let timer: ReturnType<typeof setInterval> | undefined;
  onMounted(() => {
    void task();
    timer = setInterval(() => {
      if (document.visibilityState === "visible") void task();
    }, intervalMs);
  });
  onBeforeUnmount(() => clearInterval(timer));
};
