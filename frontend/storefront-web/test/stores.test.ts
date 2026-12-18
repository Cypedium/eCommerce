import { createPinia, setActivePinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useCartStore } from "../app/stores/cart";
import { useFavoritesStore } from "../app/stores/favorites";
import { useSessionStore } from "../app/stores/session";
import { FAVORITES_STORAGE_KEY } from "../app/utils/favorites";

const cartWith = (itemCount: number) => ({ lines: [], total: { amount: 0, currency: "SEK" }, itemCount });

const memoryStorage = () => {
  const values = new Map<string, string>();
  return {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: vi.fn((key: string, value: string) => void values.set(key, value)),
    values,
  };
};

beforeEach(() => setActivePinia(createPinia()));
afterEach(() => vi.unstubAllGlobals());

describe("cart store", () => {
  it("calls the BFF cart routes and keeps the latest cart", async () => {
    const fetchMock = vi.fn(async () => cartWith(2));
    vi.stubGlobal("$fetch", fetchMock);
    const cart = useCartStore();
    await cart.load();
    await cart.add("p1", 2);
    await cart.setQuantity("p/1", 3);
    await cart.remove("p/1");
    expect(fetchMock.mock.calls).toEqual([
      ["/api/cart"],
      ["/api/cart/items", { method: "POST", body: { productId: "p1", quantity: 2 } }],
      ["/api/cart/items/p%2F1", { method: "PATCH", body: { quantity: 3 } }],
      ["/api/cart/items/p%2F1", { method: "DELETE" }],
    ]);
    expect(cart.itemCount).toBe(2);
    expect(cart.pending).toBe(false);
    cart.clear();
    expect(cart.itemCount).toBe(0);
  });

  it("keeps the error message and answers false when a request fails", async () => {
    vi.stubGlobal("$fetch", vi.fn(async () => Promise.reject(Object.assign(new Error("x"), { data: { statusMessage: "Not enough stock" } }))));
    const cart = useCartStore();
    await expect(cart.add("p1", 1)).resolves.toBe(false);
    expect(cart.error).toBeTruthy();
    expect(cart.pending).toBe(false);
  });
});

describe("cart store: parallel requests", () => {
  /** A $fetch whose answers the test releases one by one, in any order. */
  const deferredFetch = () => {
    const pending: ((value: unknown) => void)[] = [];
    const fetchMock = vi.fn(() => new Promise((resolve) => pending.push(resolve)));
    vi.stubGlobal("$fetch", fetchMock);
    return { fetchMock, answer: (index: number, value: unknown) => pending[index]!(value) };
  };

  it("shares one request between callers that load at the same time", async () => {
    const { fetchMock, answer } = deferredFetch();
    const cart = useCartStore();
    const both = Promise.all([cart.load(), cart.load()]);
    answer(0, cartWith(1));
    await both;
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const again = cart.load();
    answer(1, cartWith(1));
    await again;
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("keeps the newest answer when an older one arrives late", async () => {
    const { answer } = deferredFetch();
    const cart = useCartStore();
    const first = cart.setQuantity("p1", 2);
    const second = cart.setQuantity("p1", 3);
    answer(1, cartWith(3));
    await second;
    expect(cart.pending).toBe(false);
    answer(0, cartWith(2));
    await first;
    expect(cart.itemCount).toBe(3);
  });

  it("ignores the failure of a request that a newer one replaced", async () => {
    const pending: [(value: unknown) => void, (error: unknown) => void][] = [];
    vi.stubGlobal("$fetch", vi.fn(() => new Promise((resolve, reject) => pending.push([resolve, reject]))));
    const cart = useCartStore();
    const first = cart.add("p1", 1);
    const second = cart.add("p2", 1);
    pending[1]![0](cartWith(2));
    await second;
    pending[0]![1](Object.assign(new Error("x"), { data: { statusMessage: "Not enough stock" } }));
    await expect(first).resolves.toBe(false);
    expect(cart.error).toBe("");
    expect(cart.itemCount).toBe(2);
  });
});

describe("session store", () => {
  it("shares one request between callers that load at the same time", async () => {
    const fetchMock = vi.fn(async () => ({ user: null }));
    vi.stubGlobal("$fetch", fetchMock);
    const session = useSessionStore();
    await Promise.all([session.load(), session.load()]);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(session.loaded).toBe(true);
  });

  it("loads the signed-in user and knows whether they are a shopper", async () => {
    vi.stubGlobal("$fetch", vi.fn(async () => ({ user: { sub: "a", email: "a@b", name: "A", roles: ["customer"] } })));
    const session = useSessionStore();
    expect(session.isShopper).toBe(false);
    await session.load();
    expect(session.loaded).toBe(true);
    expect(session.isShopper).toBe(true);
  });

  it("uses the fetcher it is given (cookie forwarding during SSR)", async () => {
    const fetcher = vi.fn(async () => ({ user: null }));
    const session = useSessionStore();
    await session.load(fetcher as unknown as typeof $fetch);
    expect(fetcher).toHaveBeenCalledWith("/api/session");
    expect(session.user).toBeNull();
  });
});

describe("favorites store", () => {
  it("loads saved favorites once and saves every toggle", () => {
    const storage = memoryStorage();
    storage.values.set(FAVORITES_STORAGE_KEY, JSON.stringify(["p1"]));
    vi.stubGlobal("localStorage", storage);
    const favorites = useFavoritesStore();
    favorites.load();
    expect(favorites.has("p1")).toBe(true);
    favorites.toggle("p2");
    favorites.toggle("p1");
    expect(favorites.ids).toEqual(["p2"]);
    expect(favorites.count).toBe(1);
    expect(JSON.parse(storage.values.get(FAVORITES_STORAGE_KEY)!)).toEqual(["p2"]);
    storage.values.set(FAVORITES_STORAGE_KEY, JSON.stringify(["other"]));
    favorites.load();
    expect(favorites.ids).toEqual(["p2"]);
  });

  it("still works for the visit when storage is blocked", () => {
    vi.stubGlobal("localStorage", {
      getItem: () => {
        throw new Error("SecurityError");
      },
      setItem: () => {
        throw new Error("QuotaExceededError");
      },
    });
    const favorites = useFavoritesStore();
    favorites.load();
    expect(favorites.loaded).toBe(true);
    favorites.toggle("p1");
    expect(favorites.has("p1")).toBe(true);
  });

});
