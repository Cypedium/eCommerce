<script setup lang="ts">
import { formatMoney, type Order } from "@shop/shared";
import { errorMessage } from "../../utils/errors";

definePageMeta({ middleware: "auth" });
useSeoMeta({ title: "My orders", robots: "noindex" });

const { data: orders, error, pending } = await useFetch<Order[]>("/api/orders", { key: "my-orders" });
const dateFormat = new Intl.DateTimeFormat("en-SE", { dateStyle: "medium", timeStyle: "short" });
</script>

<template>
  <section>
    <h1>My orders</h1>
    <p v-if="error" class="alert alert-danger" role="alert">{{ errorMessage(error) }}</p>
    <p v-else-if="pending">Loading…</p>
    <div v-else-if="!orders || orders.length === 0" class="panel">
      <p>You have no orders yet.</p>
      <NuxtLink to="/" class="button">Browse products</NuxtLink>
    </div>
    <table v-else class="table">
      <caption class="visually-hidden">Your orders, newest first</caption>
      <thead>
        <tr>
          <th scope="col">Order</th>
          <th scope="col">Placed</th>
          <th scope="col">Status</th>
          <th scope="col" class="numeric">Total</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="order in orders" :key="order.id">
          <td><NuxtLink :to="`/orders/${order.id}`">{{ order.number }}</NuxtLink></td>
          <td>{{ dateFormat.format(new Date(order.createdAt)) }}</td>
          <td><StatusBadge :status="order.status" /></td>
          <td class="numeric">{{ formatMoney(order.total) }}</td>
        </tr>
      </tbody>
    </table>
  </section>
</template>
