<script setup lang="ts">
import { ORDER_STATUS_INFO, type OrderStatus } from "@shop/shared";
import { computed } from "vue";

const props = defineProps<{ status: OrderStatus }>();
const info = computed(() => ORDER_STATUS_INFO[props.status]);
</script>

<template>
  <span class="status-badge" :class="`tone-${info.tone}`">{{ info.label }}</span>
</template>
