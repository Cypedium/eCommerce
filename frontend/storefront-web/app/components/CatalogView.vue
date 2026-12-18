<script setup lang="ts">
import type { Category, ProductSummary } from "@shop/shared";
import { SEARCH_DEBOUNCE_MS, useDebouncedRef } from "../composables/useDebouncedRef";
import { createSearchIndex } from "../utils/catalog";
import { preconnectLinks } from "../utils/images";

const props = defineProps<{
  heading: string;
  intro: string;
  products: ProductSummary[];
  categories: Category[];
  activeSlug?: string;
}>();

const { siteUrl } = useRuntimeConfig().public;
useHead(() => ({ link: preconnectLinks(props.products.slice(0, 1).map((product) => product.image?.url), siteUrl) }));

const query = ref("");
// Filters after typing pauses; clearing the box shows every product at once.
const searched = useDebouncedRef(query, SEARCH_DEBOUNCE_MS, (value) => value.trim() === "");
// Rebuilt only when the product list changes, not on every keystroke.
const search = computed(() => createSearchIndex(props.products));
const matches = computed(() => search.value(searched.value));
const resultNote = computed(() => {
  if (!searched.value.trim()) return "";
  const count = matches.value.length;
  return `${count} ${count === 1 ? "product matches" : "products match"} “${searched.value.trim()}”.`;
});
</script>

<template>
  <section>
    <h1>{{ heading }}</h1>
    <p class="lead">{{ intro }}</p>
    <div role="search" class="catalog-search">
      <label for="catalog-search" class="visually-hidden">Search products</label>
      <input
        id="catalog-search"
        v-model="query"
        type="search"
        placeholder="Search products"
        autocomplete="off"
        enterkeyhint="search"
      />
    </div>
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
    <p class="visually-hidden" role="status" aria-live="polite">{{ resultNote }}</p>
    <p v-if="products.length === 0">No products here yet.</p>
    <p v-else-if="matches.length === 0">No products match “{{ searched.trim() }}”. Try another word.</p>
    <ul v-else class="product-grid">
      <li v-for="(product, position) in matches" :key="product.id">
        <ProductCard :product="product" :position="position" />
      </li>
    </ul>
  </section>
</template>
