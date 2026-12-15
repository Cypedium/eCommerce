<script setup lang="ts">
import { useCartStore } from "../stores/cart";
import { useSessionStore } from "../stores/session";

const session = useSessionStore();
const cart = useCartStore();
const route = useRoute();

const loginHref = computed(() => `/auth/login?returnTo=${encodeURIComponent(route.fullPath)}`);

// Per-user state loads in the browser only, so server-rendered catalog pages stay cacheable.
onMounted(async () => {
  if (!session.loaded) await session.load().catch(() => undefined);
  if (!cart.cart) await cart.load().catch(() => undefined);
});
</script>

<template>
  <a class="skip-link" href="#main">Skip to main content</a>
  <header class="site-header">
    <div class="container header-inner">
      <NuxtLink to="/" class="brand">Nordic Goods</NuxtLink>
      <nav aria-label="Main">
        <ul class="nav-list">
          <li><NuxtLink to="/">Products</NuxtLink></li>
          <ClientOnly>
            <li v-if="session.user">
              <NuxtLink to="/orders">My orders</NuxtLink>
            </li>
            <li>
              <NuxtLink to="/cart">
                Cart <span class="count" aria-label="items in cart">{{ cart.itemCount }}</span>
              </NuxtLink>
            </li>
            <li v-if="session.user">
              <form method="post" action="/auth/logout">
                <button type="submit" class="link-button">Sign out</button>
              </form>
            </li>
            <li v-else-if="session.loaded">
              <a :href="loginHref">Sign in</a>
            </li>
          </ClientOnly>
        </ul>
      </nav>
    </div>
  </header>
  <main id="main" class="container main" tabindex="-1">
    <slot />
  </main>
  <footer class="site-footer">
    <div class="container">
      Portfolio demo. Payments run in Klarna test mode and shipping in the PostNord sandbox: no real money or parcels move.
      <NuxtLink to="/photo-credits">Photo credits</NuxtLink>
    </div>
  </footer>
</template>
