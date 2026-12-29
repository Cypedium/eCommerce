// @vitest-environment happy-dom
import type { Order, OrderStatus, PickJob } from "@shop/shared";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import StuckOrders from "../src/components/StuckOrders.vue";
import { API_KEY, type Api, type OrderFilter } from "../src/services/api";
import { ApiError } from "../src/services/http";
import { createStuckOrderCheck, PICK_JOBS_LIMIT, waitingTime } from "../src/utils/stuck-orders";
import OrderDetailView from "../src/views/OrderDetailView.vue";
import OrdersView from "../src/views/OrdersView.vue";

const NOW = Date.parse("2026-12-29T12:00:00Z");

const order = (id: string, status: OrderStatus, minutesAgo: number): Order => {
  const at = new Date(NOW - minutesAgo * 60_000).toISOString();
  return {
    id,
    number: `SO-${id}`,
    customerId: "c1",
    customerEmail: "a@test",
    status,
    createdAt: at,
    updatedAt: at,
    lines: [],
    total: { amount: 100, currency: "SEK" },
    shippingAddress: { fullName: "Anna", street: "S 1", postalCode: "111 22", city: "Stockholm", country: "SE", email: "a@test" },
    history: [{ status, at }],
  } as Order;
};
const jobFor = (orderId: string) => ({ id: `j-${orderId}`, orderId, status: "OPEN" }) as PickJob;
const down = new ApiError({ title: "Unavailable", status: 503, detail: "Try again later." });

describe("the stuck-order check", () => {
  it("reports a packed order after 15 minutes, not before", async () => {
    const list = vi.fn(async () => []);
    const check = createStuckOrderCheck(list);
    expect((await check([order("1", "PACKED", 14)], NOW)).stuck).toEqual([]);
    expect((await check([order("1", "PACKED", 15)], NOW)).stuck).toMatchObject([{ order: { id: "1" }, reason: "NOT_SHIPPED" }]);
    expect(list).not.toHaveBeenCalled();
  });

  it("ignores orders in other states, however old", async () => {
    const check = createStuckOrderCheck(async () => []);
    const others = (["PLACED", "STOCK_RESERVED", "SHIPPED", "PAYMENT_FAILED", "CANCELLED"] as const).map((status) => order(status, status, 999));
    await check(others, NOW);
    expect((await check(others, NOW)).stuck).toEqual([]);
  });

  it("leaves a paid order alone while its pick job waits for a worker", async () => {
    const check = createStuckOrderCheck(async () => [jobFor("1")]);
    await check([order("1", "PAYMENT_CAPTURED", 600)], NOW);
    expect((await check([order("1", "PAYMENT_CAPTURED", 600)], NOW)).stuck).toEqual([]);
  });

  it("reports a paid order whose pick job is missing twice in a row", async () => {
    const jobs = vi.fn<() => Promise<PickJob[]>>().mockResolvedValue([]);
    const check = createStuckOrderCheck(jobs);
    const paid = [order("1", "PAYMENT_CAPTURED", 20)];
    expect((await check(paid, NOW)).stuck).toEqual([]);
    jobs.mockResolvedValueOnce([jobFor("1")]);
    expect((await check(paid, NOW)).stuck).toEqual([]);
    expect((await check(paid, NOW)).stuck).toEqual([]);
    expect((await check(paid, NOW)).stuck).toMatchObject([{ order: { id: "1" }, reason: "NOT_IN_QUEUE" }]);
  });

  it("does not trust a full pick queue, which may leave jobs out", async () => {
    const full = Array.from({ length: PICK_JOBS_LIMIT }, (_, index) => jobFor(`other-${index}`));
    const check = createStuckOrderCheck(async () => full);
    await check([order("1", "PAYMENT_CAPTURED", 20)], NOW);
    expect((await check([order("1", "PAYMENT_CAPTURED", 20)], NOW)).stuck).toEqual([]);
  });

  it("still reports packed orders when the pick queue cannot be read, longest wait first", async () => {
    const check = createStuckOrderCheck(async () => Promise.reject(down));
    const result = await check([order("1", "PACKED", 20), order("2", "PACKED", 90), order("3", "PAYMENT_CAPTURED", 20)], NOW);
    expect(result.stuck.map((entry) => entry.order.id)).toEqual(["2", "1"]);
    expect(result.queueFailure).toBe(down);
  });

  it("words the waiting time in minutes, hours or days", () => {
    expect(waitingTime(order("1", "PACKED", 59), NOW)).toBe("59 min");
    expect(waitingTime(order("1", "PACKED", 60), NOW)).toBe("1 h");
    expect(waitingTime(order("1", "PACKED", 47 * 60), NOW)).toBe("47 h");
    expect(waitingTime(order("1", "PACKED", 72 * 60), NOW)).toBe("3 days");
  });
});

describe("the warning in the admin app", () => {
  let view: VueWrapper;
  let orders: Order[];
  const list = vi.fn();
  const pickJobs = vi.fn();

  const open = async (component: typeof OrdersView | typeof OrderDetailView | typeof StuckOrders, path: string) => {
    const page = { template: "<div />" };
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: "/orders", component: page }, { path: "/orders/:id", component: page }],
    });
    await router.push(path);
    const api = {
      orders: { list, get: async (id: string) => orders.find((candidate) => candidate.id === id) },
      pickJobs: { list: pickJobs },
    } as unknown as Api;
    view = mount(component, { global: { plugins: [router], provide: { [API_KEY as symbol]: api } } });
    await flushPromises();
  };
  const wait = async (ms: number) => {
    await vi.advanceTimersByTimeAsync(ms);
    await flushPromises();
  };

  beforeEach(() => {
    vi.useFakeTimers({ now: NOW, toFake: ["Date", "setInterval", "clearInterval"] });
    orders = [];
    list.mockReset().mockImplementation(async (filter: OrderFilter = {}) =>
      orders.filter((candidate) => (!filter.status || candidate.status === filter.status) && !filter.from),
    );
    pickJobs.mockReset().mockResolvedValue([]);
  });
  afterEach(() => {
    view.unmount();
    vi.useRealTimers();
  });

  it("shows nothing while every order moves", async () => {
    orders = [order("1", "PACKED", 5)];
    await open(OrdersView, "/orders");
    expect(view.find("[role=alert]").exists()).toBe(false);
  });

  it("lists a stuck order that the date filter hides, until it ships", async () => {
    orders = [order("1", "PACKED", 25)];
    await open(OrdersView, "/orders?from=2026-12-29");
    expect(view.text()).toContain("No orders match these filters.");
    expect(view.get("[role=alert]").text()).toBe("1 order is stuck");
    expect(view.get(".stuck-list").text()).toContain("Packed, but not shipped for 25 min");
    expect(view.get(".stuck-list a").attributes("href")).toBe("/orders/1");
    orders = [order("1", "SHIPPED", 0)];
    await wait(30_000);
    expect(view.find("[role=alert]").exists()).toBe(false);
  });

  it("says when the check failed and keeps the last known warning", async () => {
    orders = [order("1", "PACKED", 25), order("2", "PACKED", 30)];
    await open(StuckOrders, "/orders");
    list.mockRejectedValue(down);
    await wait(30_000);
    expect(view.text()).toContain("2 orders are stuck");
    expect(view.text()).toContain("The check for stuck orders failed: Try again later.");
  });

  it("says what to do on the order's page", async () => {
    orders = [order("1", "PACKED", 25)];
    await open(OrderDetailView, "/orders/1");
    expect(view.get("[role=alert]").text()).toContain("Packed, but not shipped for 25 min");
    expect(view.get("[role=alert]").text()).toContain("label.request.dlq");
  });

  it("reports a missing pick job on the order's page at the second check", async () => {
    orders = [order("1", "PAYMENT_CAPTURED", 25)];
    await open(OrderDetailView, "/orders/1");
    expect(view.find("[role=alert]").exists()).toBe(false);
    await wait(5_000);
    expect(view.get("[role=alert]").text()).toContain("fulfillment.pick.dlq");
  });

  it("still shows the order when the pick queue cannot be read", async () => {
    orders = [order("1", "PAYMENT_CAPTURED", 25)];
    pickJobs.mockRejectedValue(down);
    await open(OrderDetailView, "/orders/1");
    expect(view.text()).toContain("Order SO-1");
    expect(view.get("[role=alert]").text()).toBe("The check for stuck orders failed: Try again later.");
  });
});
