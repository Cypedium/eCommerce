<script setup lang="ts">
import type { ProductSummary } from "@shop/shared";
import { useFavoritesStore } from "../stores/favorites";

useSeoMeta({ title: "Favorites", robots: "noindex" });

const favorites = useFavoritesStore();
const { data: products, error } = await useFetch<ProductSummary[]>("/api/catalog/products", { key: "products-all" });

// Keep the order the shopper saved them in; products removed from the catalog drop out.
const saved = computed(() => {
  const byId = new Map((products.value ?? []).map((product) => [product.id, product]));
  return favorites.ids.flatMap((id) => byId.get(id) ?? []);
});
</script>

<template>
  <section>
    <h1>Favorites</h1>
    <p class="lead">Products you saved with the heart. They are kept in this browser only.</p>
    <ClientOnly>
      <p v-if="error" class="alert alert-danger">We could not load the catalog. Try again in a moment.</p>
      <p v-else-if="saved.length === 0">
        No favorites yet. Tap the heart on a product to save it here. <NuxtLink to="/">Browse products</NuxtLink>
      </p>
      <ul v-else class="product-grid">
        <li v-for="product in saved" :key="product.id">
          <ProductCard :product="product" />
        </li>
      </ul>
    </ClientOnly>
  </section>
</template>
