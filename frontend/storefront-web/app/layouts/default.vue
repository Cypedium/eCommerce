<script setup lang="ts">
import { useCartStore } from "../stores/cart";
import { useFavoritesStore } from "../stores/favorites";
import { useSessionStore } from "../stores/session";

const session = useSessionStore();
const cart = useCartStore();
const favorites = useFavoritesStore();
const route = useRoute();

const loginHref = computed(() => `/auth/login?returnTo=${encodeURIComponent(route.fullPath)}`);

// Per-user state loads in the browser only, so server-rendered catalog pages stay cacheable.
// Session and cart do not depend on each other, so they load in parallel; a failure leaves the other untouched.
onMounted(() => {
  favorites.load();
  void Promise.allSettled([session.loaded ? undefined : session.load(), cart.cart ? undefined : cart.load()]);
});
</script>

<template>
  <a class="skip-link" href="#main">Skip to main content</a>
  <header class="site-header">
    <div class="container header-inner">
      <NuxtLink to="/" class="brand">Aurell Goods</NuxtLink>
      <nav aria-label="Main">
        <ul class="nav-list">
          <ClientOnly>
            <li v-if="session.user">
              <NuxtLink to="/orders" class="icon-link" aria-label="My orders" title="My orders">
                <AppIcon name="user" />
              </NuxtLink>
            </li>
            <li v-else-if="session.loaded">
              <a :href="loginHref" class="icon-link" aria-label="Sign in" title="Sign in">
                <AppIcon name="user" />
              </a>
            </li>
            <li>
              <NuxtLink to="/favorites" class="icon-link" title="Favorites">
                <AppIcon name="heart" />
                <span class="visually-hidden">Favorites</span>
                <span v-if="favorites.count > 0" class="icon-count">
                  {{ favorites.count }}<span class="visually-hidden"> saved</span>
                </span>
              </NuxtLink>
            </li>
            <li>
              <NuxtLink to="/cart" class="icon-link" title="Cart">
                <AppIcon name="bag" />
                <span class="visually-hidden">Cart</span>
                <span v-if="cart.itemCount > 0" class="icon-count">
                  {{ cart.itemCount }}<span class="visually-hidden"> items</span>
                </span>
              </NuxtLink>
            </li>
            <li v-if="session.user">
              <form method="post" action="/auth/logout">
                <button type="submit" class="link-button">Sign out</button>
              </form>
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
