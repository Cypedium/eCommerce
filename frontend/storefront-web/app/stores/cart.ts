import type { AddCartItemRequest, Cart, SetCartQuantityRequest } from "@shop/shared";
import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { errorMessage } from "../utils/errors";

export const useCartStore = defineStore("cart", () => {
  const cart = ref<Cart | null>(null);
  const pending = ref(false);
  const error = ref("");

  const itemCount = computed(() => cart.value?.itemCount ?? 0);

  /** Number of the most recent request. Only its answer is kept, so a slow older answer cannot overwrite a newer cart. */
  let latest = 0;
  /** A load in progress, shared by everyone who asks for the cart meanwhile (layout and cart page). */
  let loading: Promise<boolean> | undefined;

  /**
   * Runs one cart request. Never rejects: it resolves to whether the request succeeded, and a failure's message is
   * kept in `error` for the page to show, so callers need no try/catch.
   */
  const run = async (request: () => Promise<Cart>): Promise<boolean> => {
    const id = ++latest;
    pending.value = true;
    error.value = "";
    try {
      const result = await request();
      if (id === latest) cart.value = result;
      return true;
    } catch (failure) {
      if (id === latest) error.value = errorMessage(failure);
      return false;
    } finally {
      if (id === latest) pending.value = false;
    }
  };

  const load = (): Promise<boolean> =>
    (loading ??= run(() => $fetch<Cart>("/api/cart")).finally(() => {
      loading = undefined;
    }));

  const path = (productId: string) => `/api/cart/items/${encodeURIComponent(productId)}`;

  return {
    cart,
    pending,
    error,
    itemCount,
    load,
    // Bodies follow the shared request types the BFF parses them with (parseAddCartItem, parseSetCartQuantity).
    add: (productId: string, quantity: number) =>
      run(() =>
        $fetch<Cart>("/api/cart/items", { method: "POST", body: { productId, quantity } satisfies AddCartItemRequest }),
      ),
    setQuantity: (productId: string, quantity: number) =>
      run(() => $fetch<Cart>(path(productId), { method: "PATCH", body: { quantity } satisfies SetCartQuantityRequest })),
    remove: (productId: string) => run(() => $fetch<Cart>(path(productId), { method: "DELETE" })),
    clear: () => {
      cart.value = null;
    },
  };
});
