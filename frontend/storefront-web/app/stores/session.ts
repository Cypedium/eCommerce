import type { SessionUser } from "@shop/shared";
import { defineStore } from "pinia";
import { computed, ref } from "vue";

export const useSessionStore = defineStore("session", () => {
  const user = ref<SessionUser | null>(null);
  const loaded = ref(false);

  const isShopper = computed(() => user.value?.roles.includes("customer") ?? false);

  /** A load in progress, shared by everyone who asks meanwhile (layout and pages). */
  let loading: Promise<void> | undefined;

  /** Asks the BFF who is signed in. Pass useRequestFetch() during SSR so the cookie is forwarded. */
  const load = (fetcher: typeof $fetch = $fetch): Promise<void> =>
    (loading ??= (async () => {
      const result = await fetcher<{ user: SessionUser | null }>("/api/session");
      user.value = result.user;
      loaded.value = true;
    })().finally(() => {
      loading = undefined;
    }));

  return { user, loaded, isShopper, load };
});
