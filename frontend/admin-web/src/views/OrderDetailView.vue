<script setup lang="ts">
import {
  formatDateTime,
  formatMoney,
  isFailedStatus,
  isTerminalStatus,
  multiplyMoney,
  ORDER_STATUS_INFO,
  type Order,
} from "@shop/shared";
import { computed, ref } from "vue";
import { useRoute } from "vue-router";
import StatusBadge from "../components/StatusBadge.vue";
import { usePolling } from "../composables/usePolling";
import { useApi } from "../services/api";
import { errorMessage } from "../services/http";
import { createStuckOrderCheck, STUCK_REASON_INFO, type StuckOrder, waitingTime } from "../utils/stuck-orders";

const REFRESH_MS = 5_000;

const api = useApi();
const orderId = String(useRoute().params.id);
const order = ref<Order | null>(null);
const error = ref("");
const checkStuck = createStuckOrderCheck(api.pickJobs.list);
const stuck = ref<StuckOrder | null>(null);
const stuckError = ref("");

const load = async () => {
  try {
    const current = await api.orders.get(orderId);
    order.value = current;
    error.value = "";
    const result = await checkStuck([current]);
    stuck.value = result.stuck[0] ?? null;
    stuckError.value = result.queueFailure === undefined ? "" : errorMessage(result.queueFailure);
  } catch (failure) {
    error.value = errorMessage(failure);
  }
};
usePolling(load, REFRESH_MS, { until: () => !!order.value && isTerminalStatus(order.value.status) });

const failedStep = computed(() => {
  if (!order.value || !isFailedStatus(order.value.status)) return null;
  const last = order.value.history.at(-1);
  const previous = order.value.history.at(-2);
  return {
    label: ORDER_STATUS_INFO[order.value.status].label,
    after: previous ? ORDER_STATUS_INFO[previous.status].label : null,
    detail: last?.detail,
  };
});
</script>

<template>
  <section>
    <RouterLink to="/orders" class="back-link">← All orders</RouterLink>
    <p v-if="error" class="alert alert-danger" role="alert">{{ error }}</p>
    <p v-else-if="!order" role="status">Loading…</p>
    <template v-else>
      <div class="title-row">
        <h1>Order {{ order.number }}</h1>
        <StatusBadge :status="order.status" />
      </div>

      <div v-if="failedStep" class="alert alert-danger" role="alert">
        <p>
          <strong>Failed step: {{ failedStep.label }}</strong>
          <template v-if="failedStep.after"> (after “{{ failedStep.after }}”)</template>
        </p>
        <p v-if="failedStep.detail">{{ failedStep.detail }}</p>
        <p class="hint">Retry and refund from this page come in phase 2 (ADM-2).</p>
      </div>

      <div v-if="stuck" class="alert alert-danger" role="alert">
        <p><strong>{{ STUCK_REASON_INFO[stuck.reason].label }} for {{ waitingTime(stuck.order) }}</strong></p>
        <p>{{ STUCK_REASON_INFO[stuck.reason].advice }}</p>
      </div>
      <p v-if="stuckError" class="alert alert-danger" role="alert">The check for stuck orders failed: {{ stuckError }}</p>

      <div class="grid-2">
        <div class="panel">
          <h2 class="subheading">Status history</h2>
          <table class="table compact">
            <caption class="visually-hidden">Saga steps in order</caption>
            <thead>
              <tr>
                <th scope="col">Time</th>
                <th scope="col">Step</th>
                <th scope="col">Detail</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="change in order.history" :key="`${change.status}-${change.at}`">
                <td><time :datetime="change.at">{{ formatDateTime(change.at) }}</time></td>
                <td><StatusBadge :status="change.status" /></td>
                <td>{{ change.detail ?? "" }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="panel">
          <h2 class="subheading">Customer and shipping</h2>
          <p>{{ order.customerEmail }}</p>
          <address>
            {{ order.shippingAddress.fullName }}<br />
            {{ order.shippingAddress.street }}<br />
            {{ order.shippingAddress.postalCode }} {{ order.shippingAddress.city }}, {{ order.shippingAddress.country }}
          </address>
          <p v-if="order.trackingNumber">
            Tracking: <a v-if="order.trackingUrl" :href="order.trackingUrl" target="_blank" rel="noopener noreferrer">{{ order.trackingNumber }}</a>
            <span v-else>{{ order.trackingNumber }}</span>
          </p>
        </div>
      </div>

      <div class="panel">
        <h2 class="subheading">Items</h2>
        <table class="table compact">
          <thead>
            <tr>
              <th scope="col">Product</th>
              <th scope="col" class="numeric">Qty</th>
              <th scope="col" class="numeric">Unit price</th>
              <th scope="col" class="numeric">Line total</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="line in order.lines" :key="line.productId">
              <td>{{ line.name }}</td>
              <td class="numeric">{{ line.quantity }}</td>
              <td class="numeric">{{ formatMoney(line.unitPrice) }}</td>
              <td class="numeric">{{ formatMoney(multiplyMoney(line.unitPrice, line.quantity)) }}</td>
            </tr>
          </tbody>
          <tfoot>
            <tr>
              <th scope="row" colspan="3">Total</th>
              <td class="numeric"><strong>{{ formatMoney(order.total) }}</strong></td>
            </tr>
          </tfoot>
        </table>
      </div>
    </template>
  </section>
</template>
