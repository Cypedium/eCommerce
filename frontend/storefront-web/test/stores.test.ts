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

  it("keeps the error message and rethrows when a request fails", async () => {
    vi.stubGlobal("$fetch", vi.fn(async () => Promise.reject(Object.assign(new Error("x"), { data: { statusMessage: "Not enough stock" } }))));
    const cart = useCartStore();
    await expect(cart.add("p1", 1)).rejects.toThrow();
    expect(cart.error).toBeTruthy();
    expect(cart.pending).toBe(false);
  });
});

describe("session store", () => {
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
