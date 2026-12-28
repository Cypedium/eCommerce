<script setup lang="ts">
import {
  formatMoney,
  shippingAddressErrors,
  type AddressErrors,
  type CheckoutRequest,
  type CheckoutResult,
  type ShippingAddress,
} from "@shop/shared";
import { useCartStore } from "../../stores/cart";
import { useSessionStore } from "../../stores/session";
import { createCheckoutAttempt } from "../../utils/checkout-attempt";
import { errorMessage, errorStatus } from "../../utils/errors";

definePageMeta({ middleware: "auth" });
useSeoMeta({ title: "Checkout", robots: "noindex" });

const cart = useCartStore();
const session = useSessionStore();

const attempt = createCheckoutAttempt();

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
/** Field messages from the same rules the BFF and order-service apply, shown before anything is sent. */
const fieldErrors = ref<AddressErrors>({});
const outOfStock = ref(false);

onMounted(() => void cart.load());

/** Field order on the page, to focus the first field that needs fixing. */
const FIELDS: (keyof ShippingAddress)[] = ["fullName", "email", "street", "postalCode", "city", "country", "phone"];

const describedBy = (field: keyof ShippingAddress, hint?: string): string | undefined =>
  [hint, fieldErrors.value[field] ? `${field}-error` : undefined].filter(Boolean).join(" ") || undefined;

const placeOrder = async () => {
  fieldErrors.value = shippingAddressErrors(address);
  const firstInvalid = FIELDS.find((field) => fieldErrors.value[field]);
  if (firstInvalid) {
    document.getElementById(firstInvalid)?.focus();
    return;
  }
  submitting.value = true;
  error.value = "";
  outOfStock.value = false;
  try {
    const result = await $fetch<CheckoutResult>("/api/checkout", {
      method: "POST",
      body: { idempotencyKey: attempt.key(), shippingAddress: { ...address, phone: address.phone || undefined } } satisfies CheckoutRequest,
    });
    cart.clear();
    if (result.nextAction?.type === "redirect") {
      window.location.assign(result.nextAction.url); // provider-hosted payment page (Klarna test mode)
      return;
    }
    await navigateTo(`/orders/${result.order.id}?placed=1`);
  } catch (failure) {
    outOfStock.value = errorStatus(failure) === 409;
    attempt.failed(errorStatus(failure));
    if (outOfStock.value) void cart.load(); // it may have changed in another tab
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
          <input
            id="fullName"
            :aria-invalid="!!fieldErrors.fullName"
            :aria-describedby="describedBy('fullName')"
            v-model.trim="address.fullName"
            required
            maxlength="120"
            autocomplete="name"
          />
          <p v-if="fieldErrors.fullName" id="fullName-error" class="field-error">{{ fieldErrors.fullName }}</p>
        </div>
        <div class="field">
          <label for="email">Email (for order updates)</label>
          <input
            id="email"
            :aria-invalid="!!fieldErrors.email"
            :aria-describedby="describedBy('email')"
            v-model.trim="address.email"
            type="email"
            required
            autocomplete="email"
          />
          <p v-if="fieldErrors.email" id="email-error" class="field-error">{{ fieldErrors.email }}</p>
        </div>
        <div class="field">
          <label for="street">Street address</label>
          <input
            id="street"
            :aria-invalid="!!fieldErrors.street"
            :aria-describedby="describedBy('street')"
            v-model.trim="address.street"
            required
            maxlength="200"
            autocomplete="street-address"
          />
          <p v-if="fieldErrors.street" id="street-error" class="field-error">{{ fieldErrors.street }}</p>
        </div>
        <div class="field-row">
          <div class="field">
            <label for="postalCode">Postal code</label>
            <input
              id="postalCode"
              :aria-invalid="!!fieldErrors.postalCode"
              :aria-describedby="describedBy('postalCode', 'postalCode-hint')"
              v-model.trim="address.postalCode"
              required
              inputmode="numeric"
              pattern="[0-9]{3} ?[0-9]{2}"
              autocomplete="postal-code"
            />
            <p id="postalCode-hint" class="hint">For example 111 22</p>
            <p v-if="fieldErrors.postalCode" id="postalCode-error" class="field-error">{{ fieldErrors.postalCode }}</p>
          </div>
          <div class="field">
            <label for="city">City</label>
            <input
              id="city"
              :aria-invalid="!!fieldErrors.city"
              :aria-describedby="describedBy('city')"
              v-model.trim="address.city"
              required
              maxlength="100"
              autocomplete="address-level2"
            />
            <p v-if="fieldErrors.city" id="city-error" class="field-error">{{ fieldErrors.city }}</p>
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
          <input
            id="phone"
            :aria-invalid="!!fieldErrors.phone"
            :aria-describedby="describedBy('phone')"
            v-model.trim="address.phone"
            type="tel"
            maxlength="30"
            autocomplete="tel"
          />
          <p v-if="fieldErrors.phone" id="phone-error" class="field-error">{{ fieldErrors.phone }}</p>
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
