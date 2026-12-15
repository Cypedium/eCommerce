<script setup lang="ts">
import type { ImageCredit } from "@shop/shared";

defineProps<{ credit: ImageCredit }>();
</script>

<template>
  <figcaption class="photo-credit">
    Photo:
    <a :href="credit.sourceUrl" rel="noopener noreferrer" target="_blank">{{ credit.creator }}</a>,
    <a :href="credit.licenseUrl" rel="license noopener noreferrer" target="_blank">{{ credit.license }}</a>
    <span class="visually-hidden"> (links open in a new tab)</span>
  </figcaption>
</template>
