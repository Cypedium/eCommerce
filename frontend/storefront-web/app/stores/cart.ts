import type { Cart } from "@shop/shared";
import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { errorMessage } from "../utils/errors";

export const useCartStore = defineStore("cart", () => {
  const cart = ref<Cart | null>(null);
  const pending = ref(false);
  const error = ref("");

  const itemCount = computed(() => cart.value?.itemCount ?? 0);

  const run = async (request: () => Promise<Cart>): Promise<void> => {
    pending.value = true;
    error.value = "";
    try {
      cart.value = await request();
    } catch (failure) {
      error.value = errorMessage(failure);
      throw failure;
    } finally {
      pending.value = false;
    }
  };

  const path = (productId: string) => `/api/cart/items/${encodeURIComponent(productId)}`;

  return {
    cart,
    pending,
    error,
    itemCount,
    load: () => run(() => $fetch<Cart>("/api/cart")),
    add: (productId: string, quantity: number) =>
      run(() => $fetch<Cart>("/api/cart/items", { method: "POST", body: { productId, quantity } })),
    setQuantity: (productId: string, quantity: number) =>
      run(() => $fetch<Cart>(path(productId), { method: "PATCH", body: { quantity } })),
    remove: (productId: string) => run(() => $fetch<Cart>(path(productId), { method: "DELETE" })),
    clear: () => {
      cart.value = null;
    },
  };
});
