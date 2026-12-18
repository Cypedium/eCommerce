import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { startPolling } from "../src/polling.ts";

/** Lets pending promise callbacks run. */
const settle = async () => {
  for (let i = 0; i < 5; i += 1) await Promise.resolve();
};

beforeEach(() => vi.useFakeTimers());
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("startPolling", () => {
  it("runs on every interval until stopped, and first only when asked to", async () => {
    const task = vi.fn();
    const stop = startPolling(task, 1000);
    expect(task).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(2000);
    expect(task).toHaveBeenCalledTimes(2);
    stop();
    await vi.advanceTimersByTimeAsync(5000);
    expect(task).toHaveBeenCalledTimes(2);

    const immediate = vi.fn();
    startPolling(immediate, 1000, { immediate: true })();
    expect(immediate).toHaveBeenCalledTimes(1);
  });

  it("pauses while the tab is hidden", async () => {
    const document = { visibilityState: "hidden" };
    vi.stubGlobal("document", document);
    const task = vi.fn();
    const stop = startPolling(task, 1000);
    await vi.advanceTimersByTimeAsync(3000);
    expect(task).not.toHaveBeenCalled();
    document.visibilityState = "visible";
    await vi.advanceTimersByTimeAsync(1000);
    expect(task).toHaveBeenCalledTimes(1);
    stop();
  });

  it("stops for good once the condition holds", async () => {
    let done = false;
    const task = vi.fn(() => {
      done = true;
    });
    startPolling(task, 1000, { until: () => done });
    await vi.advanceTimersByTimeAsync(5000);
    expect(task).toHaveBeenCalledTimes(1);
    expect(vi.getTimerCount()).toBe(0);
  });

  it("never overlaps runs when the task is slower than the interval", async () => {
    let finish: () => void = () => undefined;
    const task = vi.fn(() => new Promise<void>((resolve) => (finish = resolve)));
    const stop = startPolling(task, 1000);
    await vi.advanceTimersByTimeAsync(3000);
    expect(task).toHaveBeenCalledTimes(1);
    finish();
    await settle();
    await vi.advanceTimersByTimeAsync(1000);
    expect(task).toHaveBeenCalledTimes(2);
    stop();
  });

  it("keeps polling after a failed run", async () => {
    const task = vi.fn(async () => Promise.reject(new Error("offline")));
    const stop = startPolling(task, 1000);
    await vi.advanceTimersByTimeAsync(2000);
    expect(task).toHaveBeenCalledTimes(2);
    stop();
  });
});
