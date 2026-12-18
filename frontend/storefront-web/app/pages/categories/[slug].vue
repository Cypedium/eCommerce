<script setup lang="ts">
import type { Category, ProductSummary } from "@shop/shared";
import { itemListJsonLd, toJsonLd } from "../../utils/catalog";

const route = useRoute();
const slug = String(route.params.slug);
const { siteUrl } = useRuntimeConfig().public;

const [{ data: products }, { data: categories }] = await Promise.all([
  useFetch<ProductSummary[]>("/api/catalog/products", { query: { category: slug }, key: `products-${slug}` }),
  useFetch<Category[]>("/api/catalog/categories", { key: "categories" }),
]);

const category = computed(() => categories.value?.find((candidate) => candidate.slug === slug));
if (!category.value) throw createError({ statusCode: 404, statusMessage: "Category not found", fatal: true });

const name = category.value.name;
const description = `${name} from Aurell Goods: ${products.value?.length ?? 0} products, shipped from Sweden.`;
useSeoMeta({ title: name, description, ogTitle: `${name} · Aurell Goods`, ogDescription: description, ogType: "website" });
useHead(() => ({
  link: [{ rel: "canonical", href: `${siteUrl}/categories/${slug}` }],
  script: [{ type: "application/ld+json", innerHTML: toJsonLd(itemListJsonLd(products.value ?? [], siteUrl)) }],
}));
</script>

<template>
  <CatalogView
    :heading="name"
    :intro="`Everything in ${name.toLowerCase()}.`"
    :products="products ?? []"
    :categories="categories ?? []"
    :active-slug="slug"
  />
</template>
