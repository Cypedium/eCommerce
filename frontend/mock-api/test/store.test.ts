import { describe, expect, it } from "vitest";
import { applyDiscount } from "@shop/shared";
import { SEED_PRODUCTS } from "../src/seed.ts";
import { createStore, SAGA_TIMEOUT_MS } from "../src/store.ts";
import { ProblemError } from "../src/problem.ts";

const address = {
  fullName: "Anna Andersson",
  street: "Storgatan 1",
  postalCode: "111 22",
  city: "Stockholm",
  country: "SE",
  email: "anna@example.test",
};
const anna = { sub: "cust-anna", email: "anna@example.test" };
const bertil = { sub: "cust-bertil", email: "bertil@example.test" };
const RETURN_URL = "http://localhost:3000/orders/x";

const setup = () => {
  let clock = new Date("2026-12-15T10:00:00Z");
  const tasks: (() => void)[] = [];
  const store = createStore({
    publicUrl: "http://localhost:4000",
    now: () => clock,
    schedule: (task) => void tasks.push(task),
  });
  return {
    store,
    advance: (ms: number) => (clock = new Date(clock.getTime() + ms)),
    runScheduled: () => tasks.splice(0).forEach((task) => task()),
  };
};

const status = (fn: () => unknown): number => {
  try {
    fn();
  } catch (error) {
    if (error instanceof ProblemError) return error.status;
    throw error;
  }
  return 200;
};

describe("mock store saga", () => {
  it("takes a paid order all the way to Shipped with a tracking number", () => {
    const { store, runScheduled } = setup();
    store.addToCart(anna.sub, "prod-1001", 2);
    const { order } = store.checkout(anna, "key-0001", address, RETURN_URL);
    expect(order.status).toBe("STOCK_RESERVED");
    expect(store.getCart(anna.sub).itemCount).toBe(0);
    expect(store.getProductBySlug("cast-iron-pan-28")?.stockAvailable).toBe(23);

    store.completePayment(order.id, true);
    const [job] = store.listPickJobs();
    expect(job?.orderId).toBe(order.id);

    store.claimPickJob(job!.id, "staff-warehouse");
    store.markPacked(job!.id, "staff-warehouse");
    expect(store.getOrder(order.id).status).toBe("PACKED");
    runScheduled();

    const shipped = store.getOrder(order.id);
    expect(shipped.status).toBe("SHIPPED");
    expect(shipped.trackingNumber).toMatch(/^PN\d+SE$/);
    expect(shipped.history.map((change) => change.status)).toEqual([
      "PLACED",
      "STOCK_RESERVED",
      "PAYMENT_CAPTURED",
      "PACKED",
      "SHIPPED",
    ]);
    expect(store.getProductBySlug("cast-iron-pan-28")?.stockAvailable).toBe(23);
  });

  it("hands out the payment page through the payment, not the checkout (ADR 0005)", () => {
    const { store } = setup();
    store.addToCart(anna.sub, "prod-1001", 1);
    const result = store.checkout(anna, "key-0009", address, RETURN_URL);
    expect(result.nextAction).toBeUndefined();

    const payment = store.getPaymentFor(anna.sub, result.order.id);
    expect(payment).toMatchObject({ orderId: result.order.id, status: "AWAITING_SHOPPER", amount: result.order.total });
    const page = new URL(payment.nextAction!.url);
    expect(page.pathname).toBe("/klarna-test/pay");
    expect(page.searchParams.get("orderId")).toBe(result.order.id);
    expect(page.searchParams.get("returnUrl")).toBe(RETURN_URL);
    expect(store.checkout(anna, "key-0009", address, RETURN_URL).nextAction).toBeUndefined();
  });

  it("reports captured, declined and expired payments without a payment page", () => {
    const { store, advance } = setup();
    const paymentStatus = (key: string, settle: (orderId: string) => void) => {
      store.addToCart(anna.sub, "prod-1002", 1);
      const { order } = store.checkout(anna, key, address, RETURN_URL);
      settle(order.id);
      const { status, failureReason, nextAction } = store.getPaymentFor(anna.sub, order.id);
      return { status, failureReason, nextAction };
    };
    expect(paymentStatus("key-p1", (id) => store.completePayment(id, true))).toEqual({ status: "CAPTURED" });
    expect(paymentStatus("key-p2", (id) => store.completePayment(id, false))).toEqual({ status: "FAILED", failureReason: "DECLINED" });
    expect(
      paymentStatus("key-p3", () => {
        advance(SAGA_TIMEOUT_MS + 1);
        store.sweepStuckOrders();
      }),
    ).toEqual({ status: "FAILED", failureReason: "EXPIRED" });
  });

  it("hides other customers' payments", () => {
    const { store } = setup();
    store.addToCart(anna.sub, "prod-1002", 1);
    const { order } = store.checkout(anna, "key-0010", address, RETURN_URL);
    expect(status(() => store.getPaymentFor(bertil.sub, order.id))).toBe(404);
    expect(status(() => store.getPaymentFor(anna.sub, "no-such-order"))).toBe(404);
  });

  it("releases reserved stock when the payment fails", () => {
    const { store } = setup();
    store.addToCart(anna.sub, "prod-1004", 3);
    const { order } = store.checkout(anna, "key-0002", address, RETURN_URL);
    expect(store.getProductBySlug("wool-blanket-grey")?.stockAvailable).toBe(1);

    store.completePayment(order.id, false);
    expect(store.getOrder(order.id).status).toBe("PAYMENT_FAILED");
    expect(store.getProductBySlug("wool-blanket-grey")?.stockAvailable).toBe(4);
    expect(store.listPickJobs()).toHaveLength(0);
  });

  it("lets exactly one of two shoppers buy the last unit", () => {
    const { store } = setup();
    store.addToCart(anna.sub, "prod-1005", 1);
    store.addToCart(bertil.sub, "prod-1005", 1);
    expect(status(() => store.checkout(anna, "key-a", address, RETURN_URL))).toBe(200);
    expect(status(() => store.checkout(bertil, "key-b", address, RETURN_URL))).toBe(409);
  });

  it("returns the same order for a repeated Idempotency-Key", () => {
    const { store } = setup();
    store.addToCart(anna.sub, "prod-1002", 1);
    const first = store.checkout(anna, "key-same", address, RETURN_URL);
    const second = store.checkout(anna, "key-same", address, RETURN_URL);
    expect(second.order.id).toBe(first.order.id);
    expect(store.listOrdersFor(anna.sub)).toHaveLength(1);
  });

  it("hides other customers' orders", () => {
    const { store } = setup();
    store.addToCart(anna.sub, "prod-1002", 1);
    const { order } = store.checkout(anna, "key-0003", address, RETURN_URL);
    expect(status(() => store.getOrderFor(bertil.sub, order.id))).toBe(404);
    expect(store.listOrdersFor(bertil.sub)).toHaveLength(0);
  });

  it("cancels orders stuck past the saga timeout and releases stock", () => {
    const { store, advance } = setup();
    store.addToCart(anna.sub, "prod-1003", 2);
    const { order } = store.checkout(anna, "key-0004", address, RETURN_URL);
    advance(SAGA_TIMEOUT_MS + 1);
    expect(store.sweepStuckOrders()).toBe(1);
    expect(store.getOrder(order.id).status).toBe("CANCELLED");
    expect(store.getProductBySlug("trail-thermos-750")?.stockAvailable).toBe(12);
  });

  it("lets only the claiming worker pack a job", () => {
    const { store } = setup();
    store.addToCart(anna.sub, "prod-1002", 1);
    const { order } = store.checkout(anna, "key-0005", address, RETURN_URL);
    store.completePayment(order.id, true);
    const [job] = store.listPickJobs();
    store.claimPickJob(job!.id, "worker-1");
    expect(status(() => store.claimPickJob(job!.id, "worker-2"))).toBe(409);
    expect(status(() => store.markPacked(job!.id, "worker-2"))).toBe(409);
  });

  it("lets the holder or an admin release a job for someone else", () => {
    const { store } = setup();
    store.addToCart(anna.sub, "prod-1002", 1);
    const { order } = store.checkout(anna, "key-0009", address, RETURN_URL);
    store.completePayment(order.id, true);
    const id = store.listPickJobs()[0]!.id;
    store.claimPickJob(id, "worker-1");
    expect(status(() => store.releasePickJob(id, "worker-2", false))).toBe(409);
    expect(store.releasePickJob(id, "worker-1", false)).toMatchObject({ status: "OPEN" });
    store.claimPickJob(id, "worker-2");
    store.releasePickJob(id, "admin-1", true);
    store.claimPickJob(id, "worker-1");
    store.markPacked(id, "worker-1");
    expect(status(() => store.releasePickJob(id, "admin-1", true))).toBe(409);
  });

  it("rejects an invalid shipping address and an empty cart", () => {
    const { store } = setup();
    store.addToCart(anna.sub, "prod-1002", 1);
    expect(status(() => store.checkout(anna, "key-0006", { ...address, postalCode: "abc" }, RETURN_URL))).toBe(400);
    expect(status(() => store.checkout(bertil, "key-0007", address, RETURN_URL))).toBe(400);
  });

  it("refuses to set stock below the reserved units", () => {
    const { store } = setup();
    store.addToCart(anna.sub, "prod-1004", 3);
    store.checkout(anna, "key-0008", address, RETURN_URL);
    expect(status(() => store.setStock("prod-1004", 2))).toBe(409);
    expect(store.setStock("prod-1004", 10)).toEqual({ productId: "prod-1004", onHand: 10, reserved: 3, available: 7 });
  });

  it("refuses a product edit based on an older version", () => {
    const { store } = setup();
    const [opened] = store.productsByIds(["prod-1004"]);
    const input = {
      slug: opened!.slug,
      sku: opened!.sku,
      name: opened!.name,
      description: opened!.description,
      priceAmount: 79900,
      currency: "SEK",
      categorySlugs: opened!.categories.map((category) => category.slug),
      images: opened!.images,
      attributes: opened!.attributes,
    };
    const saved = store.updateProduct("prod-1004", input, opened!.version);
    expect(status(() => store.updateProduct("prod-1004", { ...input, priceAmount: 1 }, opened!.version))).toBe(409);
    expect(store.updateProduct("prod-1004", input, saved.version).version).toBe(saved.version + 1);
  });

  it("accepts every seeded product as it is, and refuses a lowercase SKU or no category", () => {
    const { store } = setup();
    const inputs = store.listProducts(undefined, 200).map((product) => ({
      id: product.id,
      input: {
        slug: product.slug,
        sku: product.sku,
        name: product.name,
        description: product.description,
        priceAmount: (product.compareAtPrice ?? product.price).amount,
        currency: "SEK",
        categorySlugs: product.categories.map((category) => category.slug),
        images: product.images,
        attributes: product.attributes,
      },
    }));
    expect(inputs.filter(({ id, input }) => status(() => store.updateProduct(id, input)) !== 200)).toEqual([]);
    const { id, input } = inputs[0]!;
    expect(status(() => store.updateProduct(id, { ...input, sku: "lower-1" }))).toBe(400);
    expect(status(() => store.updateProduct(id, { ...input, categorySlugs: [] }))).toBe(400);
  });

  it("refuses to set stock that changed since it was read", () => {
    const { store } = setup();
    const { onHand } = store.getStock("prod-1004");
    store.setStock("prod-1004", onHand + 1);
    expect(status(() => store.setStock("prod-1004", 10, onHand))).toBe(409);
    expect(store.getStock("prod-1004").onHand).toBe(onHand + 1);
    expect(store.setStock("prod-1004", 10, onHand + 1).onHand).toBe(10);
  });
});

describe("mock store sales", () => {
  const firstOnSale = () => SEED_PRODUCTS.find((product) => product.discountPercent !== undefined)!;

  it("sells discounted products at the sale price and keeps the list price for comparison", () => {
    const { store } = setup();
    const seed = firstOnSale();
    const product = store.getProductBySlug(seed.slug)!;
    expect(product.compareAtPrice).toEqual({ amount: seed.priceAmount, currency: "SEK" });
    expect(product.price.amount).toBe(applyDiscount(seed.priceAmount, seed.discountPercent!));
    expect(product.price.amount).toBeLessThan(seed.priceAmount);

    const line = store.addToCart(anna.sub, seed.id, 2).lines[0]!;
    expect(line.unitPrice).toEqual(product.price);
    expect(line.lineTotal.amount).toBe(product.price.amount * 2);
  });

  it("shows full-price products without a comparison price", () => {
    const { store } = setup();
    const seed = SEED_PRODUCTS.find((product) => product.discountPercent === undefined)!;
    const product = store.getProductBySlug(seed.slug)!;
    expect(product.price.amount).toBe(seed.priceAmount);
    expect(product.compareAtPrice).toBeNull();
  });
});
