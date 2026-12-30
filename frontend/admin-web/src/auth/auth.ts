import { InMemoryWebStorage, UserManager, WebStorageStateStore, type User } from "oidc-client-ts";
import type { AppConfig } from "../config";

/**
 * Authorization Code + PKCE with oidc-client-ts. Tokens live in memory only (never localStorage):
 * a page reload signs in again, which is instant while the identity provider session is alive.
 * After sign-out everyone goes to the storefront, or back to admin-web when none is configured.
 */
export const createUserManager = (config: AppConfig): UserManager =>
  new UserManager({
    authority: config.oidcAuthority,
    client_id: config.oidcClientId,
    redirect_uri: `${window.location.origin}/callback`,
    post_logout_redirect_uri: `${config.storefrontUrl ?? window.location.origin}/`,
    response_type: "code",
    scope: "openid profile email",
    userStore: new WebStorageStateStore({ store: new InMemoryWebStorage() }),
    automaticSilentRenew: true,
  });

export interface SignInState {
  returnTo: string;
}

export const returnToFrom = (user: User): string => {
  const state = user.state as Partial<SignInState> | undefined;
  const target = state?.returnTo;
  return typeof target === "string" && target.startsWith("/") && !target.startsWith("//") ? target : "/";
};
