import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { FAVORITES_STORAGE_KEY, parseFavoriteIds, toggleFavoriteId } from "../utils/favorites";

/** Favorite products, kept in the browser only (no account or backend needed). */
export const useFavoritesStore = defineStore("favorites", () => {
  const ids = ref<string[]>([]);
  const loaded = ref(false);

  const count = computed(() => ids.value.length);
  const has = (productId: string): boolean => ids.value.includes(productId);

  const save = () => {
    try {
      localStorage.setItem(FAVORITES_STORAGE_KEY, JSON.stringify(ids.value));
    } catch {
      // Storage full or blocked (private mode): favorites still work for this visit.
    }
  };

  const load = () => {
    if (loaded.value || !import.meta.client) return;
    try {
      ids.value = parseFavoriteIds(localStorage.getItem(FAVORITES_STORAGE_KEY));
    } catch {
      ids.value = [];
    }
    loaded.value = true;
  };

  const toggle = (productId: string) => {
    ids.value = toggleFavoriteId(ids.value, productId);
    save();
  };

  return { ids, loaded, count, has, load, toggle };
});
