<script setup lang="ts">
import type { NuxtError } from "#app";

const props = defineProps<{ error: NuxtError }>();
const notFound = computed(() => props.error.statusCode === 404);

useSeoMeta({ title: () => (notFound.value ? "Page not found" : "Something went wrong"), robots: "noindex" });
</script>

<template>
  <NuxtLayout>
    <section class="panel narrow">
      <h1>{{ notFound ? "We could not find that page" : "Something went wrong" }}</h1>
      <p>{{ notFound ? "The product may have been removed or the link is wrong." : error.statusMessage }}</p>
      <button class="button" type="button" @click="clearError({ redirect: '/' })">Back to the shop</button>
    </section>
  </NuxtLayout>
</template>
