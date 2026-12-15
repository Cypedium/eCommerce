<script setup lang="ts">
import { formatMoney, type CheckoutResult, type ShippingAddress } from "@shop/shared";
import { useCartStore } from "../../stores/cart";
import { useSessionStore } from "../../stores/session";
import { errorMessage, errorStatus } from "../../utils/errors";

definePageMeta({ middleware: "auth" });
useSeoMeta({ title: "Checkout", robots: "noindex" });

const cart = useCartStore();
const session = useSessionStore();

// One key per checkout attempt: a double click or a retry after a timeout cannot create two orders.
const idempotencyKey = crypto.randomUUID();

const address = reactive<ShippingAddress>({
  fullName: session.user?.name ?? "",
  email: session.user?.email ?? "",
  street: "",
  postalCode: "",
  city: "",
  country: "SE",
  phone: "",
});
const submitting = ref(false);
const error = ref("");
const outOfStock = ref(false);

onMounted(() => cart.load().catch(() => undefined));

const placeOrder = async () => {
  submitting.value = true;
  error.value = "";
  outOfStock.value = false;
  try {
    const result = await $fetch<CheckoutResult>("/api/checkout", {
      method: "POST",
      body: { idempotencyKey, shippingAddress: { ...address, phone: address.phone || undefined } },
    });
    cart.clear();
    if (result.nextAction?.type === "redirect") {
      window.location.assign(result.nextAction.url); // provider-hosted payment page (Klarna test mode)
      return;
    }
    await navigateTo(`/orders/${result.order.id}?placed=1`);
  } catch (failure) {
    outOfStock.value = errorStatus(failure) === 409;
    error.value = errorMessage(failure);
    submitting.value = false;
  }
};
</script>

<template>
  <section>
    <h1>Checkout</h1>
    <div v-if="cart.cart && cart.cart.lines.length === 0" class="panel">
      <p>Your cart is empty.</p>
      <NuxtLink to="/" class="button">Browse products</NuxtLink>
    </div>
    <div v-else class="checkout-layout">
      <form class="panel form" novalidate @submit.prevent="placeOrder">
        <h2 class="subheading">Shipping address</h2>
        <div class="field">
          <label for="fullName">Full name</label>
          <input id="fullName" v-model.trim="address.fullName" required maxlength="120" autocomplete="name" />
        </div>
        <div class="field">
          <label for="email">Email (for order updates)</label>
          <input id="email" v-model.trim="address.email" type="email" required autocomplete="email" />
        </div>
        <div class="field">
          <label for="street">Street address</label>
          <input id="street" v-model.trim="address.street" required maxlength="200" autocomplete="street-address" />
        </div>
        <div class="field-row">
          <div class="field">
            <label for="postalCode">Postal code</label>
            <input
              id="postalCode"
              v-model.trim="address.postalCode"
              required
              inputmode="numeric"
              pattern="[0-9]{3} ?[0-9]{2}"
              autocomplete="postal-code"
              aria-describedby="postalCode-hint"
            />
            <p id="postalCode-hint" class="hint">For example 111 22</p>
          </div>
          <div class="field">
            <label for="city">City</label>
            <input id="city" v-model.trim="address.city" required maxlength="100" autocomplete="address-level2" />
          </div>
        </div>
        <div class="field">
          <label for="country">Country</label>
          <select id="country" v-model="address.country" autocomplete="country">
            <option value="SE">Sweden</option>
          </select>
        </div>
        <div class="field">
          <label for="phone">Phone (optional)</label>
          <input id="phone" v-model.trim="address.phone" type="tel" maxlength="30" autocomplete="tel" />
        </div>

        <div v-if="error" class="alert alert-danger" role="alert">
          <p>{{ error }}</p>
          <NuxtLink v-if="outOfStock" to="/cart">Update your cart</NuxtLink>
        </div>

        <button type="submit" class="button button-wide" :disabled="submitting || !cart.cart">
          {{ submitting ? "Placing order…" : "Continue to payment" }}
        </button>
        <p class="hint">You pay on Klarna's page in test mode. Card details never reach this shop.</p>
      </form>

      <aside class="panel" aria-labelledby="summary-heading">
        <h2 id="summary-heading" class="subheading">Order summary</h2>
        <p v-if="!cart.cart">Loading…</p>
        <template v-else>
          <ul class="summary-list">
            <li v-for="line in cart.cart.lines" :key="line.productId">
              <span>{{ line.quantity }} × {{ line.name }}</span>
              <span>{{ formatMoney(line.lineTotal) }}</span>
            </li>
          </ul>
          <p class="summary-total">
            <span>Total</span><strong>{{ formatMoney(cart.cart.total) }}</strong>
          </p>
        </template>
      </aside>
    </div>
  </section>
</template>
