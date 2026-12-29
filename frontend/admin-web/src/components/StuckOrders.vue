<script setup lang="ts">
import { ref } from "vue";
import { usePolling } from "../composables/usePolling";
import { useApi } from "../services/api";
import { errorMessage } from "../services/http";
import { createStuckOrderCheck, STUCK_REASON_INFO, type StuckOrder, waitingTime } from "../utils/stuck-orders";

const REFRESH_MS = 30_000;

const api = useApi();
const check = createStuckOrderCheck(api.pickJobs.list);
const stuck = ref<StuckOrder[]>([]);
const error = ref("");

// Its own requests, without the page's date filter: an old order must not hide its own warning.
const load = async () => {
  try {
    const [packed, paid] = await Promise.all([
      api.orders.list({ status: "PACKED" }),
      api.orders.list({ status: "PAYMENT_CAPTURED" }),
    ]);
    const result = await check([...packed, ...paid]);
    stuck.value = result.stuck;
    error.value = result.queueFailure === undefined ? "" : errorMessage(result.queueFailure);
  } catch (failure) {
    error.value = errorMessage(failure);
  }
};
usePolling(load, REFRESH_MS);
</script>

<template>
  <div v-if="stuck.length > 0" class="alert alert-danger">
    <p role="alert">
      <strong>{{ stuck.length === 1 ? "1 order is stuck" : `${stuck.length} orders are stuck` }}</strong>
    </p>
    <ul class="stuck-list">
      <li v-for="{ order, reason } in stuck" :key="order.id">
        <RouterLink :to="`/orders/${order.id}`">{{ order.number }}</RouterLink>:
        {{ STUCK_REASON_INFO[reason].label }} for {{ waitingTime(order) }}
      </li>
    </ul>
  </div>
  <p v-if="error" class="alert alert-danger" role="alert">The check for stuck orders failed: {{ error }}</p>
</template>
