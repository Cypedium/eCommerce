import type { SessionUser } from "@shop/shared";
import type { User, UserManager } from "oidc-client-ts";
import { defineStore } from "pinia";
import { computed, shallowRef } from "vue";
import { returnToFrom, type SignInState } from "../auth/auth";
import { userFromClaims } from "../auth/roles";

export const useAuthStore = defineStore("auth", () => {
  const manager = shallowRef<UserManager | null>(null);
  const oidcUser = shallowRef<User | null>(null);

  const user = computed<SessionUser | null>(() =>
    oidcUser.value && !oidcUser.value.expired ? userFromClaims(oidcUser.value.profile as Record<string, unknown>) : null,
  );

  const requireManager = (): UserManager => {
    if (!manager.value) throw new Error("Auth not initialised");
    return manager.value;
  };

  const init = async (userManager: UserManager): Promise<void> => {
    manager.value = userManager;
    userManager.events.addUserLoaded((loaded) => {
      oidcUser.value = loaded;
    });
    userManager.events.addUserUnloaded(() => {
      oidcUser.value = null;
    });
    userManager.events.addSilentRenewError(() => {
      oidcUser.value = null;
    });
    oidcUser.value = await userManager.getUser();
  };

  return {
    user,
    accessToken: (): string | null => (oidcUser.value && !oidcUser.value.expired ? oidcUser.value.access_token : null),
    init,
    signIn: (returnTo: string) => requireManager().signinRedirect({ state: { returnTo } satisfies SignInState }),
    /** Completes the redirect from the identity provider and returns where to go next. */
    completeSignIn: async (): Promise<string> => {
      const signedIn = await requireManager().signinRedirectCallback();
      oidcUser.value = signedIn;
      return returnToFrom(signedIn);
    },
    signOut: async () => {
      const userManager = requireManager();
      const idToken = oidcUser.value?.id_token;
      await userManager.removeUser();
      await userManager.signoutRedirect({ id_token_hint: idToken });
    },
  };
});
