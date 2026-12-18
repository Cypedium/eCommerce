import { describe, expect, it, vi } from "vitest";
import { createTtlCache } from "../server/lib/ttl-cache";

const setup = (maxEntries = 10) => {
  let time = 0;
  const cache = createTtlCache<string | null>({ ttlMs: 1_000, staleMs: 5_000, maxEntries, now: () => time });
  return { cache, advance: (ms: number) => void (time += ms) };
};

describe("ttl cache", () => {
  it("returns a fresh value without loading again", async () => {
    const { cache, advance } = setup();
    const loader = vi.fn(async () => "v1");
    expect(await cache.get("k", loader)).toBe("v1");
    advance(999);
    expect(await cache.get("k", loader)).toBe("v1");
    expect(loader).toHaveBeenCalledTimes(1);
  });

  it("serves a stale value at once and reloads it in the background", async () => {
    const { cache, advance } = setup();
    await cache.get("k", async () => "v1");
    advance(1_000);
    const reload = vi.fn(async () => "v2");
    expect(await cache.get("k", reload)).toBe("v1");
    expect(reload).toHaveBeenCalledTimes(1);
    await new Promise((resolve) => setTimeout(resolve));
    expect(await cache.get("k", reload)).toBe("v2");
  });

  it("keeps serving the stale value when the background reload fails", async () => {
    const { cache, advance } = setup();
    await cache.get("k", async () => "v1");
    advance(2_000);
    expect(await cache.get("k", async () => Promise.reject(new Error("down")))).toBe("v1");
    await new Promise((resolve) => setTimeout(resolve));
    expect(await cache.get("k", async () => "v2")).toBe("v1");
  });

  it("loads again once the value is too old to serve", async () => {
    const { cache, advance } = setup();
    await cache.get("k", async () => "v1");
    advance(6_000);
    expect(await cache.get("k", async () => "v2")).toBe("v2");
  });

  it("shares one load between concurrent misses", async () => {
    const { cache } = setup();
    const loader = vi.fn(async () => "v1");
    expect(await Promise.all([cache.get("k", loader), cache.get("k", loader)])).toEqual(["v1", "v1"]);
    expect(loader).toHaveBeenCalledTimes(1);
  });

  it("never stores failures or null", async () => {
    const { cache } = setup();
    await expect(cache.get("k", async () => Promise.reject(new Error("down")))).rejects.toThrow("down");
    expect(await cache.get("k", async () => null)).toBeNull();
    expect(cache.size()).toBe(0);
    expect(await cache.get("k", async () => "v1")).toBe("v1");
  });

  it("evicts the oldest key beyond the limit", async () => {
    const { cache } = setup(2);
    await cache.get("a", async () => "a");
    await cache.get("b", async () => "b");
    await cache.get("c", async () => "c");
    expect(cache.size()).toBe(2);
    const loader = vi.fn(async () => "a2");
    expect(await cache.get("a", loader)).toBe("a2");
    expect(loader).toHaveBeenCalledTimes(1);
    cache.clear();
    expect(cache.size()).toBe(0);
  });
});
