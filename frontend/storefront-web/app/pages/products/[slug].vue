<script setup lang="ts">
import type { Product } from "@shop/shared";
import { useCartStore } from "../../stores/cart";
import { metaDescription, productJsonLd, productUrl, stockLabel, toJsonLd } from "../../utils/catalog";
import { preconnectLinks } from "../../utils/images";

const MAX_SELECTABLE = 10;

const route = useRoute();
const slug = String(route.params.slug);
const { siteUrl } = useRuntimeConfig().public;

const { data: product, error } = await useFetch<Product>(`/api/catalog/products/${encodeURIComponent(slug)}`, {
  key: `product-${slug}`,
});
if (error.value || !product.value) {
  throw createError({ statusCode: error.value?.statusCode ?? 404, statusMessage: "Product not found", fatal: true });
}

const current = product.value;
const description = metaDescription(current.description);
useSeoMeta({
  title: current.name,
  description,
  ogTitle: current.name,
  ogDescription: description,
  ogType: "website",
  ogImage: current.images[0]?.url,
});
useHead({
  link: [{ rel: "canonical", href: productUrl(siteUrl, current.slug) }, ...preconnectLinks([current.images[0]?.url], siteUrl)],
  script: [{ type: "application/ld+json", innerHTML: toJsonLd(productJsonLd(current, siteUrl)) }],
});

const cart = useCartStore();
const quantity = ref(1);
const status = ref("");
const maxQuantity = computed(() => Math.min(MAX_SELECTABLE, product.value?.stockAvailable ?? 0));

const addToCart = async () => {
  status.value = "";
  const added = await cart.add(current.id, quantity.value);
  status.value = added ? `Added ${quantity.value} × ${current.name} to your cart.` : cart.error;
};
</script>

<template>
  <article v-if="product" class="product-detail">
    <NuxtLink to="/" class="back-link">← All products</NuxtLink>
    <div class="product-layout">
      <figure v-if="product.images[0]" class="product-figure">
        <!-- The largest paint on the page: fetched ahead of everything else. -->
        <img
          :src="product.images[0].url"
          :alt="product.images[0].alt"
          width="600"
          height="450"
          class="product-image"
          fetchpriority="high"
        />
        <PhotoCredit v-if="product.images[0].credit" :credit="product.images[0].credit" />
      </figure>
      <div>
        <h1>{{ product.name }}</h1>
        <PriceTag :price="product.price" :compare-at-price="product.compareAtPrice" large />
        <p class="stock" :class="{ 'stock-out': product.stockAvailable <= 0 }">{{ stockLabel(product.stockAvailable) }}</p>
        <p>{{ product.description }}</p>

        <form v-if="product.stockAvailable > 0" class="add-to-cart" @submit.prevent="addToCart">
          <label for="quantity">Quantity</label>
          <select id="quantity" v-model.number="quantity">
            <option v-for="n in maxQuantity" :key="n" :value="n">{{ n }}</option>
          </select>
          <button type="submit" class="button" :disabled="cart.pending">Add to cart</button>
        </form>
        <p class="form-status" role="status" aria-live="polite">
          {{ status }}
          <NuxtLink v-if="status && !cart.error" to="/cart">View cart</NuxtLink>
        </p>

        <h2 class="subheading">Details</h2>
        <dl class="attributes">
          <template v-for="attribute in product.attributes" :key="attribute.name">
            <dt>{{ attribute.name }}</dt>
            <dd>{{ attribute.value }}</dd>
          </template>
          <dt>Article number</dt>
          <dd>{{ product.sku }}</dd>
        </dl>
      </div>
    </div>
  </article>
</template>
