<script setup lang="ts">
import { formatMoney, type Product } from "@shop/shared";
import { stockLabel } from "../utils/catalog";

defineProps<{ product: Product }>();
</script>

<template>
  <article class="product-card">
    <NuxtLink :to="`/products/${product.slug}`" class="product-card-link">
      <img
        v-if="product.images[0]"
        :src="product.images[0].url"
        :alt="product.images[0].alt"
        width="600"
        height="450"
        loading="lazy"
      />
      <h2 class="product-card-title">{{ product.name }}</h2>
    </NuxtLink>
    <p class="price">{{ formatMoney(product.price) }}</p>
    <p class="stock" :class="{ 'stock-out': product.stockAvailable <= 0 }">{{ stockLabel(product.stockAvailable) }}</p>
  </article>
</template>
