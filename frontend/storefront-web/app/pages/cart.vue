<script setup lang="ts">
import { formatMoney } from "@shop/shared";
import { useCartStore } from "../stores/cart";
import { useSessionStore } from "../stores/session";

useSeoMeta({ title: "Your cart", robots: "noindex" });

const cart = useCartStore();
const session = useSessionStore();

onMounted(async () => {
  await Promise.all([cart.load(), session.loaded ? undefined : session.load()]).catch(() => undefined);
});

const onQuantity = (productId: string, event: Event) => {
  const value = Number((event.target as HTMLInputElement).value);
  if (Number.isInteger(value) && value >= 1 && value <= 99) cart.setQuantity(productId, value).catch(() => undefined);
};

/** The store keeps the error message for the alert above the table. */
const removeLine = (productId: string) => cart.remove(productId).catch(() => undefined);

const overStock = computed(() => cart.cart?.lines.some((line) => line.quantity > line.stockAvailable) ?? false);
</script>

<template>
  <section>
    <h1>Your cart</h1>
    <p v-if="cart.error" class="alert alert-danger" role="alert">{{ cart.error }}</p>
    <p v-if="!cart.cart && cart.pending">Loading your cart…</p>
    <div v-else-if="!cart.cart || cart.cart.lines.length === 0" class="panel">
      <p>Your cart is empty.</p>
      <NuxtLink to="/" class="button">Browse products</NuxtLink>
    </div>
    <template v-else>
      <table class="table">
        <caption class="visually-hidden">Products in your cart</caption>
        <thead>
          <tr>
            <th scope="col">Product</th>
            <th scope="col">Price</th>
            <th scope="col">Quantity</th>
            <th scope="col" class="numeric">Total</th>
            <th scope="col"><span class="visually-hidden">Remove</span></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="line in cart.cart.lines" :key="line.productId">
            <td>
              <NuxtLink :to="`/products/${line.slug}`">{{ line.name }}</NuxtLink>
              <p v-if="line.quantity > line.stockAvailable" class="field-error">
                Only {{ line.stockAvailable }} in stock
              </p>
            </td>
            <td>{{ formatMoney(line.unitPrice) }}</td>
            <td>
              <label :for="`qty-${line.productId}`" class="visually-hidden">Quantity of {{ line.name }}</label>
              <input
                :id="`qty-${line.productId}`"
                type="number"
                min="1"
                max="99"
                inputmode="numeric"
                class="qty-input"
                :value="line.quantity"
                :disabled="cart.pending"
                @change="onQuantity(line.productId, $event)"
              />
            </td>
            <td class="numeric">{{ formatMoney(line.lineTotal) }}</td>
            <td>
              <button
                type="button"
                class="icon-button"
                :aria-label="`Remove ${line.name} from cart`"
                title="Remove"
                :disabled="cart.pending"
                @click="removeLine(line.productId)"
              >
                <AppIcon name="trash" :size="20" />
              </button>
            </td>
          </tr>
        </tbody>
        <tfoot>
          <tr>
            <th scope="row" colspan="3">Total (incl. VAT, free shipping)</th>
            <td class="numeric total">{{ formatMoney(cart.cart.total) }}</td>
            <td />
          </tr>
        </tfoot>
      </table>
      <div class="actions">
        <NuxtLink to="/" class="button button-secondary">Keep shopping</NuxtLink>
        <template v-if="!overStock">
          <NuxtLink v-if="session.user" to="/checkout" class="button">Go to checkout</NuxtLink>
          <a v-else href="/auth/login?returnTo=%2Fcheckout" class="button">Sign in to check out</a>
        </template>
      </div>
    </template>
  </section>
</template>
