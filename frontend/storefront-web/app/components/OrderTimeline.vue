<script setup lang="ts">
import { STEP_STATE_TEXT, timelineSteps, type OrderStatus } from "@shop/shared";

const props = defineProps<{ status: OrderStatus }>();
const steps = computed(() => timelineSteps(props.status));
</script>

<template>
  <ol class="timeline" aria-label="Order progress">
    <li
      v-for="step in steps"
      :key="step.status"
      :class="`step-${step.state}`"
      :aria-current="step.state === 'current' ? 'step' : undefined"
    >
      <span class="step-dot" aria-hidden="true" />
      <span>{{ step.label }}</span>
      <span class="visually-hidden">{{ STEP_STATE_TEXT[step.state] }}</span>
    </li>
  </ol>
</template>
