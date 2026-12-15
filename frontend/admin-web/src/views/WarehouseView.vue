<script setup lang="ts">
import type { PickJob } from "@shop/shared";
import { computed, reactive, ref } from "vue";
import { usePolling } from "../composables/usePolling";
import { useApi } from "../services/api";
import { errorMessage } from "../services/http";
import { useAuthStore } from "../stores/auth";
import { formatDateTime, minutesSince } from "../utils/format";

const REFRESH_MS = 10_000;

const api = useApi();
const auth = useAuthStore();
const jobs = ref<PickJob[]>([]);
const loading = ref(true);
const busy = ref(false);
const error = ref("");
const notice = ref("");
/** Lines the worker has ticked off (stand-in for scanning). Keyed by job ID, then product ID. */
const picked = reactive<Record<string, Record<string, boolean>>>({});

const load = async () => {
  try {
    jobs.value = await api.pickJobs.list();
    error.value = "";
  } catch (failure) {
    error.value = errorMessage(failure);
  } finally {
    loading.value = false;
  }
};
usePolling(load, REFRESH_MS);

const mine = computed(() => jobs.value.find((job) => job.status === "CLAIMED" && job.claimedBy === auth.user?.sub) ?? null);
const open = computed(() => jobs.value.filter((job) => job.status === "OPEN"));
const allPicked = computed(() => !!mine.value && mine.value.lines.every((line) => picked[mine.value!.id]?.[line.productId]));

const act = async (action: () => Promise<unknown>, done: string) => {
  busy.value = true;
  error.value = "";
  notice.value = "";
  try {
    await action();
    notice.value = done;
  } catch (failure) {
    error.value = errorMessage(failure);
  } finally {
    busy.value = false;
    await load();
  }
};

const claimOldest = () => {
  const oldest = open.value[0];
  if (!oldest) return;
  return act(() => api.pickJobs.claim(oldest.id), `You claimed order ${oldest.orderNumber}.`);
};

const markPacked = () => {
  const job = mine.value;
  if (!job) return;
  return act(async () => {
    await api.pickJobs.packed(job.id);
    delete picked[job.id];
  }, `Order ${job.orderNumber} is packed. The shipping label is being created.`);
};

const toggle = (jobId: string, productId: string, value: boolean) => {
  picked[jobId] = { ...(picked[jobId] ?? {}), [productId]: value };
};
</script>

<template>
  <section class="warehouse">
    <h1>Pick queue</h1>
    <p v-if="error" class="alert alert-danger" role="alert">{{ error }}</p>
    <p v-if="notice" class="alert alert-success" role="status">{{ notice }}</p>
    <p v-if="loading" role="status">Loading jobs…</p>

    <div v-else-if="mine" class="panel job">
      <h2 class="subheading">Your job: order {{ mine.orderNumber }}</h2>
      <p class="hint">Pick each item, tick it off, then mark the order packed.</p>
      <ul class="pick-list">
        <li v-for="line in mine.lines" :key="line.productId">
          <label class="pick-line">
            <input
              type="checkbox"
              :checked="picked[mine.id]?.[line.productId] ?? false"
              @change="toggle(mine.id, line.productId, ($event.target as HTMLInputElement).checked)"
            />
            <span class="pick-qty">{{ line.quantity }} ×</span>
            <span>
              {{ line.name }}
              <span class="hint">{{ line.sku }}</span>
            </span>
          </label>
        </li>
      </ul>
      <p>
        Ship to {{ mine.shippingAddress.fullName }}, {{ mine.shippingAddress.postalCode }} {{ mine.shippingAddress.city }}
      </p>
      <button type="button" class="button button-large" :disabled="busy || !allPicked" @click="markPacked">Mark packed</button>
    </div>

    <div v-else class="panel job">
      <p v-if="open.length === 0">No orders waiting. New jobs appear here automatically.</p>
      <template v-else>
        <p>
          <strong>{{ open.length }}</strong> {{ open.length === 1 ? "order is" : "orders are" }} waiting. The oldest has waited
          {{ minutesSince(open[0]!.createdAt) }} min.
        </p>
        <button type="button" class="button button-large" :disabled="busy" @click="claimOldest">Claim oldest order</button>
      </template>
    </div>

    <h2 class="subheading">Queue</h2>
    <table class="table">
      <caption class="visually-hidden">Open and claimed pick jobs, oldest first. Refreshes every 10 seconds.</caption>
      <thead>
        <tr>
          <th scope="col">Order</th>
          <th scope="col">Waiting since</th>
          <th scope="col">Items</th>
          <th scope="col">State</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="job in jobs" :key="job.id">
          <td>{{ job.orderNumber }}</td>
          <td>{{ formatDateTime(job.createdAt) }}</td>
          <td>{{ job.lines.reduce((count, line) => count + line.quantity, 0) }}</td>
          <td>{{ job.status === "OPEN" ? "Open" : job.claimedBy === auth.user?.sub ? "Claimed by you" : "Claimed" }}</td>
        </tr>
        <tr v-if="jobs.length === 0">
          <td colspan="4">The queue is empty.</td>
        </tr>
      </tbody>
    </table>
  </section>
</template>
