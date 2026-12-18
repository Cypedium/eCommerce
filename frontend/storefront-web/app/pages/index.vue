<script setup lang="ts">
import type { Category, ProductSummary } from "@shop/shared";
import { itemListJsonLd, toJsonLd } from "../utils/catalog";

const { siteUrl } = useRuntimeConfig().public;
const [{ data: products }, { data: categories }] = await Promise.all([
  useFetch<ProductSummary[]>("/api/catalog/products", { key: "products-all" }),
  useFetch<Category[]>("/api/catalog/categories", { key: "categories" }),
]);

const description = "Kitchen, home and outdoor goods made to last. Free shipping in Sweden with PostNord.";
useSeoMeta({ title: "All products", description, ogTitle: "Aurell Goods", ogDescription: description, ogType: "website" });
useHead(() => ({
  link: [{ rel: "canonical", href: `${siteUrl}/` }],
  script: [{ type: "application/ld+json", innerHTML: toJsonLd(itemListJsonLd(products.value ?? [], siteUrl)) }],
}));
</script>

<template>
  <CatalogView
    heading="All products"
    intro="Kitchen, home and outdoor goods made to last."
    :products="products ?? []"
    :categories="categories ?? []"
  />
</template>
