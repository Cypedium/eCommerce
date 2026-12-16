<script setup lang="ts">
import { formatMoney, type Money } from "@shop/shared";

const props = defineProps<{ price: Money; compareAtPrice?: Money | null; large?: boolean }>();

const onSale = computed(() => !!props.compareAtPrice && props.compareAtPrice.amount > props.price.amount);
</script>

<template>
  <p class="price" :class="{ 'price-large': large, 'price-sale': onSale }">
    <template v-if="onSale">
      <span class="visually-hidden">Sale price</span>
      <span class="price-now">{{ formatMoney(price) }}</span>
      <span class="visually-hidden">, was</span>
      <del class="price-was">{{ formatMoney(compareAtPrice!) }}</del>
    </template>
    <template v-else>{{ formatMoney(price) }}</template>
  </p>
</template>
