import type { SessionUser } from "@shop/shared";
import { defineStore } from "pinia";
import { computed, ref } from "vue";

export const useSessionStore = defineStore("session", () => {
  const user = ref<SessionUser | null>(null);
  const loaded = ref(false);

  const isShopper = computed(() => user.value?.roles.includes("customer") ?? false);

  /** Asks the BFF who is signed in. Pass useRequestFetch() during SSR so the cookie is forwarded. */
  const load = async (fetcher: typeof $fetch = $fetch): Promise<void> => {
    const result = await fetcher<{ user: SessionUser | null }>("/api/session");
    user.value = result.user;
    loaded.value = true;
  };

  return { user, loaded, isShopper, load };
});
