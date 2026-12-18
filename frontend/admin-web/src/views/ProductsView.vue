<script setup lang="ts">
import { formatMoney, type Product } from "@shop/shared";
import { onMounted, ref } from "vue";
import { useApi } from "../services/api";
import { errorMessage } from "../services/http";
import { categoryNames } from "../utils/product-form";

const LOW_STOCK = 5;

const api = useApi();
const products = ref<Product[]>([]);
const loading = ref(true);
const error = ref("");

onMounted(async () => {
  try {
    products.value = await api.catalog.products();
  } catch (failure) {
    error.value = errorMessage(failure);
  } finally {
    loading.value = false;
  }
});
</script>

<template>
  <section>
    <div class="title-row">
      <h1>Products</h1>
      <RouterLink to="/products/new" class="button">New product</RouterLink>
    </div>
    <p v-if="error" class="alert alert-danger" role="alert">{{ error }}</p>
    <p v-else-if="loading" role="status">Loading products…</p>
    <table v-else class="table">
      <caption class="visually-hidden">All products</caption>
      <thead>
        <tr>
          <th scope="col">Name</th>
          <th scope="col">Article number</th>
          <th scope="col">Categories</th>
          <th scope="col" class="numeric">Price</th>
          <th scope="col" class="numeric">Available</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="product in products" :key="product.id">
          <td><RouterLink :to="`/products/${product.id}`">{{ product.name }}</RouterLink></td>
          <td>{{ product.sku }}</td>
          <td>{{ categoryNames(product) }}</td>
          <td class="numeric">{{ formatMoney(product.price) }}</td>
          <td class="numeric">
            <span :class="{ 'text-danger': product.stockAvailable <= LOW_STOCK }">{{ product.stockAvailable }}</span>
          </td>
        </tr>
      </tbody>
    </table>
  </section>
</template>
