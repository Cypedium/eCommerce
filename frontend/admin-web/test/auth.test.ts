import type { User, UserManager } from "oidc-client-ts";
import { createPinia, setActivePinia } from "pinia";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { createUserManager, returnToFrom } from "../src/auth/auth";
import { parseConfig } from "../src/config";
import { useAuthStore } from "../src/stores/auth";

const config = parseConfig({
  apiBaseUrl: "https://apim.test",
  catalogGraphqlUrl: "https://apim.test/catalog/graphql",
  oidcAuthority: "https://idp.test",
  oidcClientId: "admin-web",
});

const oidcUser = (roles: string[], extra: Partial<User> = {}) =>
  ({
    access_token: "access-1",
    id_token: "id-1",
    expired: false,
    profile: { sub: "staff-admin", email: "admin@example.test", name: "Ada", roles },
    state: { returnTo: "/products" },
    ...extra,
  }) as unknown as User;

/** UserManager stand-in that records calls and lets tests fire its events. */
const fakeManager = (initial: User | null = null) => {
  const handlers: Record<string, (user?: User) => void> = {};
  const manager = {
    events: {
      addUserLoaded: (fn: (user: User) => void) => void (handlers.loaded = fn as (user?: User) => void),
      addUserUnloaded: (fn: () => void) => void (handlers.unloaded = fn),
      addSilentRenewError: (fn: () => void) => void (handlers.renewError = fn),
    },
    getUser: vi.fn(async () => initial),
    signinRedirect: vi.fn(async () => undefined),
    signinRedirectCallback: vi.fn(async () => oidcUser(["admin"])),
    removeUser: vi.fn(async () => undefined),
    signoutRedirect: vi.fn(async () => undefined),
  };
  return { manager, asManager: manager as unknown as UserManager, fire: (name: string, user?: User) => handlers[name]!(user) };
};

beforeEach(() => setActivePinia(createPinia()));

describe("user manager", () => {
  it("uses Authorization Code + PKCE with tokens kept in memory only", () => {
    const settings = createUserManager(config).settings;
    expect(settings.authority).toBe("https://idp.test");
    expect(settings.client_id).toBe("admin-web");
    expect(settings.response_type).toBe("code");
    expect(settings.redirect_uri).toBe(`${window.location.origin}/callback`);
    expect(settings.post_logout_redirect_uri).toBe(`${window.location.origin}/`);
    expect(settings.userStore.constructor.name).toBe("WebStorageStateStore");
    expect(window.localStorage.length).toBe(0);
  });

  it.each([
    [{ returnTo: "/orders/1" }, "/orders/1"],
    [{ returnTo: "//evil.test" }, "/"],
    [{ returnTo: "https://evil.test" }, "/"],
    [undefined, "/"],
  ])("returns to a same-site path only (%o)", (state, expected) => {
    expect(returnToFrom({ state } as unknown as User)).toBe(expected);
  });
});

describe("auth store", () => {
  it("throws when used before init", () => {
    expect(() => useAuthStore().signIn("/")).toThrow(/not initialised/);
  });

  it("restores the current user and follows the manager's events", async () => {
    const { asManager, fire } = fakeManager(oidcUser(["admin"]));
    const auth = useAuthStore();
    await auth.init(asManager);
    expect(auth.user).toMatchObject({ sub: "staff-admin", roles: ["admin"] });
    expect(auth.accessToken()).toBe("access-1");

    fire("unloaded");
    expect(auth.user).toBeNull();
    fire("loaded", oidcUser(["warehouse"]));
    expect(auth.user?.roles).toEqual(["warehouse"]);
    fire("renewError");
    expect(auth.accessToken()).toBeNull();
  });

  it("treats an expired token as signed out", async () => {
    const { asManager } = fakeManager(oidcUser(["admin"], { expired: true }));
    const auth = useAuthStore();
    await auth.init(asManager);
    expect(auth.user).toBeNull();
    expect(auth.accessToken()).toBeNull();
  });

  it("signs in with the return path as state and completes the redirect", async () => {
    const { manager, asManager } = fakeManager();
    const auth = useAuthStore();
    await auth.init(asManager);
    await auth.signIn("/orders");
    expect(manager.signinRedirect).toHaveBeenCalledWith({ state: { returnTo: "/orders" } });
    await expect(auth.completeSignIn()).resolves.toBe("/products");
    expect(auth.user?.roles).toEqual(["admin"]);
  });

  it("sends warehouse staff back to the storefront after sign-out", async () => {
    const { manager, asManager } = fakeManager(oidcUser(["warehouse"]));
    const auth = useAuthStore();
    await auth.init(asManager, { storefrontUrl: "https://shop.test" });
    await auth.signOut();
    expect(manager.signoutRedirect).toHaveBeenCalledWith({ id_token_hint: "id-1", post_logout_redirect_uri: "https://shop.test/" });
  });

  it("signs out at the identity provider with the ID token as hint", async () => {
    const { manager, asManager } = fakeManager(oidcUser(["admin"]));
    const auth = useAuthStore();
    await auth.init(asManager);
    await auth.signOut();
    expect(manager.removeUser).toHaveBeenCalled();
    expect(manager.signoutRedirect).toHaveBeenCalledWith({ id_token_hint: "id-1" });
  });
});

describe("config", () => {
  it("reads the optional storefront URL without a trailing slash", () => {
    expect(config.storefrontUrl).toBeUndefined();
    expect(parseConfig({ ...config, storefrontUrl: "https://shop.test/" }).storefrontUrl).toBe("https://shop.test");
  });
});
