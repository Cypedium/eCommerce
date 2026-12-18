export interface PollingOptions {
  /** Run the task once right away, even in a hidden tab, then on every interval. */
  immediate?: boolean;
  /** Stop for good once this is true. Checked before every run. */
  until?: () => boolean;
}

/** False outside a browser. Read through globalThis so the package also type-checks without DOM types (Nuxt server). */
const tabHidden = (): boolean =>
  (globalThis as { document?: { visibilityState?: string } }).document?.visibilityState === "hidden";

/**
 * Runs `task` every `intervalMs` and returns a function that stops it. It does no lifecycle wiring, so each app binds it
 * to its own components.
 * - Skips the interval while the tab is hidden, so a forgotten tab does not keep calling the API.
 * - Skips a run while the previous one is still going, so a slow API never gets overlapping requests.
 * - Stops by itself once `until` holds, for example when an order can no longer change.
 * The task reports its own errors; a rejection is caught here only so that it cannot stop the polling.
 */
export const startPolling = (
  task: () => Promise<unknown> | unknown,
  intervalMs: number,
  { immediate = false, until }: PollingOptions = {},
): (() => void) => {
  let running = false;

  const run = async (): Promise<void> => {
    if (until?.()) {
      stop();
      return;
    }
    if (running) return;
    running = true;
    try {
      await task();
    } catch {
      // See above: the task shows its own errors.
    } finally {
      running = false;
    }
  };

  const timer = setInterval(() => {
    if (!tabHidden()) void run();
  }, intervalMs);
  const stop = (): void => clearInterval(timer);

  if (immediate) void run();
  return stop;
};
