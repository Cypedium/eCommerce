<script setup lang="ts">
import { useFavoritesStore } from "../stores/favorites";

const props = defineProps<{ productId: string; productName: string }>();

const favorites = useFavoritesStore();
const active = computed(() => favorites.has(props.productId));
</script>

<template>
  <button
    type="button"
    class="favorite-button"
    :class="{ 'favorite-active': active }"
    :aria-pressed="active"
    :aria-label="`Save ${productName} to favorites`"
    @click="favorites.toggle(productId)"
  >
    <AppIcon name="heart" :filled="active" :size="18" />
  </button>
</template>
