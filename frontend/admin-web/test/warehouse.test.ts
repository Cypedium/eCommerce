// @vitest-environment happy-dom
import type { PickJob } from "@shop/shared";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import type { User, UserManager } from "oidc-client-ts";
import { createPinia, setActivePinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { API_KEY, type Api } from "../src/services/api";
import { ApiError } from "../src/services/http";
import { useAuthStore } from "../src/stores/auth";
import WarehouseView from "../src/views/WarehouseView.vue";

const job = (claimedBy?: string): PickJob => ({
  id: "j1",
  orderId: "o1",
  orderNumber: "SO-1",
  status: claimedBy ? "CLAIMED" : "OPEN",
  createdAt: "2026-12-28T10:00:00Z",
  ...(claimedBy ? { claimedBy } : {}),
  lines: [{ productId: "p1", sku: "A", name: "Mug", quantity: 2 }],
  shippingAddress: { fullName: "Anna", street: "S 1", postalCode: "111 22", city: "Stockholm", country: "SE", email: "a@test" },
});

let view: VueWrapper;

const open = async (sub: string, role: string, pickJobs: Record<string, unknown>) => {
  const manager = {
    events: { addUserLoaded: vi.fn(), addUserUnloaded: vi.fn(), addSilentRenewError: vi.fn() },
    getUser: async () => ({ access_token: "t", expired: false, profile: { sub, email: "e", name: "N", roles: [role] } }) as unknown as User,
  };
  await useAuthStore().init(manager as unknown as UserManager);
  view = mount(WarehouseView, { global: { provide: { [API_KEY as symbol]: { pickJobs } as unknown as Api } } });
  await flushPromises();
};
const button = (text: string) => view.findAll("button").find((candidate) => candidate.text().startsWith(text));
const click = async (text: string) => {
  await button(text)!.trigger("click");
  await flushPromises();
};

beforeEach(() => setActivePinia(createPinia()));
afterEach(() => {
  view.unmount();
  vi.restoreAllMocks();
});

describe("releasing a pick job", () => {
  it("lets a worker put their own job back", async () => {
    const list = vi.fn().mockResolvedValueOnce([job("w1")]).mockResolvedValue([job()]);
    const release = vi.fn(async () => job());
    await open("w1", "warehouse", { list, release });
    await click("Release order");
    expect(release).toHaveBeenCalledWith("j1");
    expect(view.text()).toContain("Order SO-1 is back in the queue.");
    expect(button("Claim oldest order")).toBeDefined();
  });

  it("does not offer a worker someone else's job", async () => {
    await open("w1", "warehouse", { list: async () => [job("w2")] });
    expect(button("Release")).toBeUndefined();
  });

  it("lets an admin release any claimed job after confirming, but not claim", async () => {
    const release = vi.fn(async () => job());
    await open("a1", "admin", { list: async () => [job("w1")], release });
    expect(button("Claim")).toBeUndefined();
    window.confirm = vi.fn().mockReturnValueOnce(false).mockReturnValueOnce(true);
    await click("Release");
    expect(release).not.toHaveBeenCalled();
    await click("Release");
    expect(release).toHaveBeenCalledWith("j1");
  });

  it("keeps showing why an action failed after the queue refreshes", async () => {
    const release = vi.fn().mockRejectedValue(new ApiError({ title: "Conflict", status: 409, detail: "This job is already packed." }));
    await open("w1", "warehouse", { list: async () => [job("w1")], release });
    await click("Release order");
    expect(view.get("[role=alert]").text()).toBe("This job is already packed.");
  });
});
