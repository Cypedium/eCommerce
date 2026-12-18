import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { effectScope, nextTick, ref } from "vue";
import { useDebouncedRef } from "../app/composables/useDebouncedRef";

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

const setup = () => {
  const scope = effectScope();
  const source = ref("");
  const debounced = scope.run(() => useDebouncedRef(source, 150, (value) => value === ""))!;
  return { scope, source, debounced };
};

describe("useDebouncedRef", () => {
  it("follows the source only after it stops changing", async () => {
    const { source, debounced } = setup();
    source.value = "m";
    await nextTick();
    vi.advanceTimersByTime(100);
    source.value = "mu";
    await nextTick();
    vi.advanceTimersByTime(100);
    expect(debounced.value).toBe("");
    vi.advanceTimersByTime(50);
    expect(debounced.value).toBe("mu");
  });

  it("copies an immediate value at once and drops the pending one", async () => {
    const { source, debounced } = setup();
    source.value = "mug";
    await nextTick();
    source.value = "";
    await nextTick();
    expect(debounced.value).toBe("");
    vi.advanceTimersByTime(500);
    expect(debounced.value).toBe("");
  });

  it("stops when its scope is disposed", async () => {
    const { scope, source, debounced } = setup();
    source.value = "mug";
    await nextTick();
    scope.stop();
    vi.advanceTimersByTime(500);
    expect(debounced.value).toBe("");
  });
});
