<script setup lang="ts">
import { formatDateTime, formatMoney, ORDER_STATUS_INFO, ORDER_STATUSES, type Order, type OrderStatus } from "@shop/shared";
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import StatusBadge from "../components/StatusBadge.vue";
import StuckOrders from "../components/StuckOrders.vue";
import { usePolling } from "../composables/usePolling";
import { useApi } from "../services/api";
import { errorMessage } from "../services/http";

const REFRESH_MS = 10_000;

const api = useApi();
const route = useRoute();
const router = useRouter();

const queryString = (value: unknown): string => (typeof value === "string" ? value : "");
const status = ref<OrderStatus | "">(ORDER_STATUSES.includes(route.query.status as OrderStatus) ? (route.query.status as OrderStatus) : "");
const from = ref(queryString(route.query.from));
const to = ref(queryString(route.query.to));

const allInRange = ref<Order[]>([]);
const loading = ref(true);
const error = ref("");

// One request per refresh: the date range goes to the API (ADM-1); the status filter and the
// per-status counts are worked out from that one result.
const load = async () => {
  try {
    allInRange.value = await api.orders.list({ from: from.value || undefined, to: to.value || undefined });
    error.value = "";
  } catch (failure) {
    error.value = errorMessage(failure);
  } finally {
    loading.value = false;
  }
};

usePolling(load, REFRESH_MS);

watch([status, from, to], () => {
  const query: Record<string, string> = {};
  if (status.value) query.status = status.value;
  if (from.value) query.from = from.value;
  if (to.value) query.to = to.value;
  void router.replace({ query });
});
watch([from, to], () => void load());

const counts = computed(() => {
  const result = Object.fromEntries(ORDER_STATUSES.map((value) => [value, 0])) as Record<OrderStatus, number>;
  for (const order of allInRange.value) result[order.status] += 1;
  return result;
});
const orders = computed(() => (status.value ? allInRange.value.filter((order) => order.status === status.value) : allInRange.value));
</script>

<template>
  <section>
    <h1>Orders</h1>
    <StuckOrders />

    <ul class="status-cards" aria-label="Orders by status">
      <li v-for="value in ORDER_STATUSES" :key="value">
        <button
          type="button"
          class="status-card"
          :class="[`tone-${ORDER_STATUS_INFO[value].tone}`, { active: status === value }]"
          :aria-pressed="status === value"
          @click="status = status === value ? '' : value"
        >
          <span class="status-count">{{ counts[value] }}</span>
          <span>{{ ORDER_STATUS_INFO[value].label }}</span>
        </button>
      </li>
    </ul>

    <form class="filters" @submit.prevent>
      <div class="field">
        <label for="status">Status</label>
        <select id="status" v-model="status">
          <option value="">All statuses</option>
          <option v-for="value in ORDER_STATUSES" :key="value" :value="value">{{ ORDER_STATUS_INFO[value].label }}</option>
        </select>
      </div>
      <div class="field">
        <label for="from">Placed from</label>
        <input id="from" v-model="from" type="date" />
      </div>
      <div class="field">
        <label for="to">Placed to</label>
        <input id="to" v-model="to" type="date" />
      </div>
    </form>

    <p v-if="error" class="alert alert-danger" role="alert">{{ error }}</p>
    <p v-else-if="loading" role="status">Loading orders…</p>
    <p v-else-if="orders.length === 0" class="panel">No orders match these filters.</p>
    <table v-else class="table">
      <caption class="visually-hidden">Orders, newest first. Refreshes every 10 seconds.</caption>
      <thead>
        <tr>
          <th scope="col">Order</th>
          <th scope="col">Placed</th>
          <th scope="col">Customer</th>
          <th scope="col">Status</th>
          <th scope="col">Last change</th>
          <th scope="col" class="numeric">Total</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="order in orders" :key="order.id">
          <td><RouterLink :to="`/orders/${order.id}`">{{ order.number }}</RouterLink></td>
          <td>{{ formatDateTime(order.createdAt) }}</td>
          <td>{{ order.customerEmail }}</td>
          <td><StatusBadge :status="order.status" /></td>
          <td>{{ formatDateTime(order.updatedAt) }}</td>
          <td class="numeric">{{ formatMoney(order.total) }}</td>
        </tr>
      </tbody>
    </table>
  </section>
</template>
