<script setup lang="ts">
import type { Product } from "@shop/shared";

const { siteUrl } = useRuntimeConfig().public;
// The only list that needs photo credits, so the only one that asks for whole products.
const { data: products } = await useFetch<Product[]>("/api/catalog/products", { query: { view: "full" }, key: "products-full" });

const credited = computed(() =>
  (products.value ?? []).flatMap((product) =>
    product.images[0]?.credit ? [{ product, credit: product.images[0].credit }] : [],
  ),
);

const description = "Who took the product photos on Aurell Goods, and the open licenses they are shared under.";
useSeoMeta({ title: "Photo credits", description });
useHead({ link: [{ rel: "canonical", href: `${siteUrl}/photo-credits` }] });
</script>

<template>
  <section>
    <h1>Photo credits</h1>
    <p class="lead">
      The product photos in this demo shop are openly licensed photos found through
      <a href="https://openverse.org" rel="noopener noreferrer">Openverse</a>. Thank you to every photographer.
    </p>
    <ul class="credits-list">
      <li v-for="{ product, credit } in credited" :key="product.id">
        <NuxtLink :to="`/products/${product.slug}`">{{ product.name }}</NuxtLink>:
        <a :href="credit.sourceUrl" rel="noopener noreferrer">{{ credit.creator }}</a>,
        <a :href="credit.licenseUrl" rel="license noopener noreferrer">{{ credit.license }}</a>
      </li>
    </ul>
  </section>
</template>
