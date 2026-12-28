<script setup lang="ts">
import { computed } from "vue";
import { useAuthStore } from "./stores/auth";

const auth = useAuthStore();
const isAdmin = computed(() => auth.user?.roles.includes("admin") ?? false);
const isStaff = computed(() => isAdmin.value || (auth.user?.roles.includes("warehouse") ?? false));
</script>

<template>
  <a class="skip-link" href="#main">Skip to main content</a>
  <header class="app-header">
    <div class="container header-inner">
      <RouterLink to="/" class="brand">Aurell Goods <span>admin</span></RouterLink>
      <nav v-if="auth.user" aria-label="Main">
        <ul class="nav-list">
          <li v-if="isAdmin"><RouterLink to="/orders">Orders</RouterLink></li>
          <li v-if="isAdmin"><RouterLink to="/products">Products</RouterLink></li>
          <li v-if="isStaff"><RouterLink to="/warehouse">Pick queue</RouterLink></li>
          <li class="user">
            <span>{{ auth.user.name }}</span>
            <button type="button" class="link-button" @click="auth.signOut()">Sign out</button>
          </li>
        </ul>
      </nav>
    </div>
  </header>
  <main id="main" class="container main" tabindex="-1">
    <RouterView />
  </main>
</template>
