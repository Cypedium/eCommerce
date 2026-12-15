import { useSessionStore } from "../stores/session";

/** Pages behind sign-in. The BFF enforces this too; this only sends the shopper to sign in first. */
export default defineNuxtRouteMiddleware(async (to) => {
  const session = useSessionStore();
  if (!session.loaded) await session.load(useRequestFetch());
  if (!session.user) {
    return navigateTo(`/auth/login?returnTo=${encodeURIComponent(to.fullPath)}`, { external: true });
  }
});
