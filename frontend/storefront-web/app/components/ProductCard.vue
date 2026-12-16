<script setup lang="ts">
import { discountPercent, type Product } from "@shop/shared";
import { stockLabel } from "../utils/catalog";

const props = defineProps<{ product: Product }>();

const discount = computed(() => discountPercent(props.product.price, props.product.compareAtPrice));
</script>

<template>
  <article class="product-card">
    <div class="product-card-media">
      <NuxtLink :to="`/products/${product.slug}`" class="product-card-link">
        <img
          v-if="product.images[0]"
          :src="product.images[0].url"
          :alt="product.images[0].alt"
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
