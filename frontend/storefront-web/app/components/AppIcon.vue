<script setup lang="ts">
/** Outline icons drawn with currentColor. Decorative: the parent control carries the accessible name. */
defineProps<{ name: "user" | "heart" | "bag" | "trash"; filled?: boolean; size?: number }>();
</script>

<template>
  <svg
    class="icon"
    :width="size ?? 24"
    :height="size ?? 24"
    viewBox="0 0 24 24"
    :fill="filled ? 'currentColor' : 'none'"
    stroke="currentColor"
    stroke-width="1.6"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
    focusable="false"
  >
    <template v-if="name === 'user'">
      <circle cx="12" cy="8" r="4" fill="none" />
      <path d="M4 21c0-4.4 3.6-7 8-7s8 2.6 8 7" fill="none" />
    </template>
    <path
      v-else-if="name === 'heart'"
      d="M12 20.5s-7.5-4.6-9.2-9.3C1.7 8 3.6 4.5 7.1 4.5c2 0 3.6 1.1 4.9 3 1.3-1.9 2.9-3 4.9-3 3.5 0 5.4 3.5 4.3 6.7-1.7 4.7-9.2 9.3-9.2 9.3z"
    />
    <template v-else-if="name === 'trash'">
      <path d="M4 6.5h16" fill="none" />
      <path d="M9.5 6.5V4.8a1 1 0 0 1 1-1h3a1 1 0 0 1 1 1v1.7" fill="none" />
      <path d="M6 6.5l.9 12.6a1.5 1.5 0 0 0 1.5 1.4h7.2a1.5 1.5 0 0 0 1.5-1.4L18 6.5" fill="none" />
      <path d="M10 10.5v6M14 10.5v6" fill="none" />
    </template>
    <template v-else>
      <path d="M8.5 8V6.8a3.5 3.5 0 0 1 7 0V8" fill="none" />
      <path d="M5 8.5h14l-1 11.2a1.5 1.5 0 0 1-1.5 1.3h-9a1.5 1.5 0 0 1-1.5-1.3z" fill="none" />
    </template>
  </svg>
</template>
