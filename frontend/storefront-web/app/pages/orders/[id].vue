<script setup lang="ts">
import { formatMoney, isFailedStatus, isTerminalStatus, multiplyMoney, ORDER_STATUS_INFO, type Order } from "@shop/shared";
import { errorMessage } from "../../utils/errors";

definePageMeta({ middleware: "auth" });

/** Order events reach the status page within 5 s (PRD): poll while the order is still moving. */
const POLL_INTERVAL_MS = 3000;

const route = useRoute();
const orderId = String(route.params.id);
const justPlaced = route.query.placed === "1";

const { data: order, error, refresh } = await useFetch<Order>(`/api/orders/${encodeURIComponent(orderId)}`, {
  key: `order-${orderId}`,
});
useSeoMeta({ title: () => (order.value ? `Order ${order.value.number}` : "Order"), robots: "noindex" });

const dateFormat = new Intl.DateTimeFormat("en-SE", { dateStyle: "medium", timeStyle: "short" });
const failed = computed(() => (order.value ? isFailedStatus(order.value.status) : false));
const info = computed(() => (order.value ? ORDER_STATUS_INFO[order.value.status] : null));
const failureDetail = computed(() => order.value?.history.at(-1)?.detail);

let timer: ReturnType<typeof setInterval> | undefined;
onMounted(() => {
  timer = setInterval(() => {
    if (order.value && isTerminalStatus(order.value.status)) {
      clearInterval(timer);
      return;
    }
    refresh();
  }, POLL_INTERVAL_MS);
});
onBeforeUnmount(() => clearInterval(timer));
</script>

<template>
  <section>
    <NuxtLink to="/orders" class="back-link">← My orders</NuxtLink>
    <p v-if="error" class="alert alert-danger" role="alert">{{ errorMessage(error, "We could not load this order.") }}</p>
    <template v-else-if="order && info">
      <div v-if="justPlaced && !failed" class="alert alert-success" role="status">
        Thank you! Your order number is <strong>{{ order.number }}</strong>. We have emailed a confirmation to
        {{ order.customerEmail }}.
      </div>

      <h1>Order {{ order.number }}</h1>
      <div class="status-line" aria-live="polite">
        <StatusBadge :status="order.status" />
        <span>{{ info.description }}</span>
      </div>

      <div v-if="failed" class="alert alert-danger" role="alert">
        <p>{{ failureDetail ?? info.description }}</p>
        <NuxtLink to="/">Back to the shop</NuxtLink>
      </div>
      <OrderTimeline v-else :status="order.status" />

      <p v-if="order.trackingNumber" class="panel tracking">
        Tracking number <strong>{{ order.trackingNumber }}</strong>
        <a v-if="order.trackingUrl" :href="order.trackingUrl" rel="noopener noreferrer" target="_blank">
          Track with PostNord<span class="visually-hidden"> (opens in a new tab)</span>
        </a>
      </p>

      <div class="order-columns">
        <div class="panel">
          <h2 class="subheading">Items</h2>
          <ul class="summary-list">
            <li v-for="line in order.lines" :key="line.productId">
              <span>{{ line.quantity }} × {{ line.name }}</span>
              <span>{{ formatMoney(multiplyMoney(line.unitPrice, line.quantity)) }}</span>
            </li>
          </ul>
          <p class="summary-total"><span>Total</span><strong>{{ formatMoney(order.total) }}</strong></p>
        </div>
        <div class="panel">
          <h2 class="subheading">Shipping to</h2>
          <address>
            {{ order.shippingAddress.fullName }}<br />
            {{ order.shippingAddress.street }}<br />
            {{ order.shippingAddress.postalCode }} {{ order.shippingAddress.city }}<br />
            Sweden
          </address>
        </div>
      </div>

      <h2 class="subheading">History</h2>
      <ol class="history">
        <li v-for="change in order.history" :key="`${change.status}-${change.at}`">
          <time :datetime="change.at">{{ dateFormat.format(new Date(change.at)) }}</time>
          <span>{{ ORDER_STATUS_INFO[change.status].label }}</span>
          <span v-if="change.detail" class="hint">{{ change.detail }}</span>
        </li>
      </ol>
    </template>
  </section>
</template>
