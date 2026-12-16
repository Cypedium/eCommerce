import { createPinia, setActivePinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useSessionStore } from "../app/stores/session";

const user = { sub: "a", email: "a@b", name: "A", roles: ["customer"] };

beforeEach(() => {
  setActivePinia(createPinia());
  vi.stubGlobal("defineNuxtRouteMiddleware", (middleware: unknown) => middleware);
  vi.stubGlobal("defineNuxtPlugin", (plugin: unknown) => plugin);
  vi.stubGlobal("navigateTo", vi.fn((to: string, options: unknown) => ({ to, options })));
});
afterEach(() => vi.unstubAllGlobals());

describe("auth route middleware", () => {
  const run = async () => {
    const middleware = (await import("../app/middleware/auth")).default as unknown as (to: { fullPath: string }) => Promise<unknown>;
    return middleware({ fullPath: "/orders/1?x=1" });
  };

  it("sends a signed-out shopper to sign in and back", async () => {
    vi.stubGlobal("useRequestFetch", () => vi.fn(async () => ({ user: null })));
    const result = await run();
    expect(result).toEqual({ to: "/auth/login?returnTo=%2Forders%2F1%3Fx%3D1", options: { external: true } });
  });

  it("lets a signed-in shopper through without asking again", async () => {
    const fetcher = vi.fn(async () => ({ user }));
    vi.stubGlobal("useRequestFetch", () => fetcher);
    expect(await run()).toBeUndefined();
    expect(await run()).toBeUndefined();
    expect(fetcher).toHaveBeenCalledTimes(1);
    expect(useSessionStore().user).toEqual(user);
  });
});

describe("pinia plugin", () => {
  type Plugin = { setup: (nuxtApp: unknown) => { provide: { pinia: ReturnType<typeof createPinia> } } };
  const plugin = async () => (await import("../app/plugins/pinia")).default as unknown as Plugin;

  const fakeNuxtApp = (payload: Record<string, unknown> = {}) => ({ vueApp: { use: vi.fn() }, payload, hook: vi.fn() });

  it("restores the state from the payload in the browser", async () => {
    const nuxtApp = fakeNuxtApp({ pinia: { session: { user, loaded: true } } });
    const { provide } = (await plugin()).setup(nuxtApp);
    expect(nuxtApp.vueApp.use).toHaveBeenCalledWith(provide.pinia);
    expect(provide.pinia.state.value).toEqual({ session: { user, loaded: true } });
  });
});
