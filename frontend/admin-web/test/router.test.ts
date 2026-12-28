import type { User, UserManager } from "oidc-client-ts";
import { createPinia, setActivePinia } from "pinia";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { createAppRouter } from "../src/router";
import { useAuthStore } from "../src/stores/auth";

const signInAs = async (roles: string[] | null) => {
  const user = roles
    ? ({ access_token: "t", expired: false, profile: { sub: "u", email: "u@test", name: "U", roles } } as unknown as User)
    : null;
  const manager = {
    events: { addUserLoaded: vi.fn(), addUserUnloaded: vi.fn(), addSilentRenewError: vi.fn() },
    getUser: vi.fn(async () => user),
    signinRedirect: vi.fn(async () => undefined),
  };
  await useAuthStore().init(manager as unknown as UserManager);
  return manager;
};

const open = async (path: string) => {
  const router = createAppRouter();
  await router.push(path);
  return router.currentRoute.value;
};

beforeEach(() => {
  setActivePinia(createPinia());
  window.history.replaceState(null, "", "/start");
});

describe("admin router", () => {
  it("sends admins home to the order dashboard and sets the page title", async () => {
    await signInAs(["admin"]);
    expect((await open("/")).path).toBe("/orders");
    expect(document.title).toBe("Orders · Aurell Goods admin");
  });

  it("sends warehouse staff home to the pick queue", async () => {
    await signInAs(["warehouse"]);
    expect((await open("/")).path).toBe("/warehouse");
  });

  it("lets admins into the pick queue, but not customers", async () => {
    await signInAs(["admin"]);
    expect((await open("/warehouse")).name).toBe("warehouse");
    await signInAs(["customer"]);
    expect((await open("/warehouse")).name).toBe("forbidden");
  });

  it("starts sign-in for a signed-out user and stays put", async () => {
    const manager = await signInAs(null);
    const route = await open("/products");
    expect(manager.signinRedirect).toHaveBeenCalledWith({ state: { returnTo: "/products" } });
    expect(route.path).not.toBe("/products");
  });

  it("shows No access when the role does not match", async () => {
    await signInAs(["warehouse"]);
    const route = await open("/orders");
    expect(route.name).toBe("forbidden");
    expect(document.title).toBe("No access · Aurell Goods admin");
  });

  it("opens public pages without a role, and unknown paths as not found", async () => {
    await signInAs(null);
    expect((await open("/callback")).name).toBe("callback");
    expect((await open("/no/such/page")).name).toBe("not-found");
  });
});
