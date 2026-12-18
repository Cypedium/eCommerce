<script setup lang="ts">
import { discountPercent, type ProductSummary } from "@shop/shared";
import { stockLabel } from "../utils/catalog";

const props = defineProps<{ product: ProductSummary }>();

const discount = computed(() => discountPercent(props.product.price, props.product.compareAtPrice));
</script>

<template>
  <article class="product-card">
    <div class="product-card-media">
      <NuxtLink :to="`/products/${product.slug}`" class="product-card-link">
        <img
          v-if="product.image"
          :src="product.image.url"
          :alt="product.image.alt"
          width="600"
          height="720"
          loading="lazy"
        />
        <h2 class="product-card-title">{{ product.name }}</h2>
      </NuxtLink>
      <span v-if="discount > 0" class="discount-badge">-{{ discount }}%</span>
      <ClientOnly>
        <FavoriteButton :product-id="product.id" :product-name="product.name" />
      </ClientOnly>
    </div>
    <PriceTag :price="product.price" :compare-at-price="product.compareAtPrice" />
    <p class="stock" :class="{ 'stock-out': product.stockAvailable <= 0 }">{{ stockLabel(product.stockAvailable) }}</p>
  </article>
</template>
