<script setup lang="ts">
import type { Category, Product } from "@shop/shared";

defineProps<{
  heading: string;
  intro: string;
  products: Product[];
  categories: Category[];
  activeSlug?: string;
}>();
</script>

<template>
  <section>
    <h1>{{ heading }}</h1>
    <p class="lead">{{ intro }}</p>
    <nav aria-label="Categories" class="category-nav">
      <NuxtLink to="/" :aria-current="activeSlug ? undefined : 'page'">All</NuxtLink>
      <NuxtLink
        v-for="category in categories"
        :key="category.id"
        :to="`/categories/${category.slug}`"
        :aria-current="category.slug === activeSlug ? 'page' : undefined"
      >
        {{ category.name }}
      </NuxtLink>
    </nav>
    <p v-if="products.length === 0">No products here yet.</p>
    <ul v-else class="product-grid">
      <li v-for="product in products" :key="product.id">
        <ProductCard :product="product" />
      </li>
    </ul>
  </section>
</template>
