import { startPolling, type PollingOptions } from "@shop/shared";
import { onBeforeUnmount, onMounted } from "vue";

/**
 * Runs `task` at mount and then every `intervalMs` while the component is mounted (see `startPolling`: paused in a
 * hidden tab, no overlapping runs, stops once `until` holds).
 */
export const usePolling = (
  task: () => Promise<unknown> | unknown,
  intervalMs: number,
  options: Omit<PollingOptions, "immediate"> = {},
): void => {
  let stop = (): void => undefined;
  onMounted(() => {
    stop = startPolling(task, intervalMs, { ...options, immediate: true });
  });
  onBeforeUnmount(() => stop());
};
