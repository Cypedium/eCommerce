<script setup lang="ts">
definePageMeta({ middleware: "auth" });
useSeoMeta({ title: "Order received", robots: "noindex" });

// The payment page sends the shopper back here with ?orderId=… (see order-service contract).
const orderId = useRoute().query.orderId;
if (typeof orderId === "string" && orderId) {
  await navigateTo(`/orders/${encodeURIComponent(orderId)}?placed=1`, { replace: true });
}
</script>

<template>
  <section class="panel narrow">
    <h1>We could not find your order</h1>
    <p>Your order may still have been placed. Check your orders for its status.</p>
    <NuxtLink to="/orders" class="button">My orders</NuxtLink>
  </section>
</template>
