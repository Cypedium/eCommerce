import { randomUUID } from "node:crypto";
import {
  applyDiscount,
  multiplyMoney,
  sumMoney,
  type Cart,
  type Category,
  type CheckoutResult,
  type EditableProduct,
  type Order,
  type OrderStatus,
  type Payment,
  type PickJob,
  type Product,
  type ProductImage,
  type ProductInput,
  InvalidInput,
  MAX_LINE_QUANTITY,
  parseQuantity,
  parseShippingAddress,
} from "@shop/shared";
import { badRequest, conflict, notFound } from "./problem.ts";
import { SEED_CATEGORIES, SEED_PRODUCTS } from "./seed.ts";

/**
 * In-memory stand-in for catalog-, order-, inventory-, payment- and fulfillment-service.
 * It follows the same saga as the real services (CLAUDE.md §6) so the UI can be built and
 * demoed end to end. It is a local dev tool only and is never deployed.
 */

const CURRENCY = "SEK";
export const SAGA_TIMEOUT_MS = 15 * 60 * 1000;
const LABEL_DELAY_MS = 3000;

interface ProductRecord {
  id: string;
  slug: string;
  sku: string;
  name: string;
  description: string;
  /** List price before any sale discount. */
  priceAmount: number;
  discountPercent?: number;
  categorySlugs: string[];
  attributes: { name: string; value: string }[];
  images: ProductImage[];
  onHand: number;
  reserved: number;
  /** Counts admin edits. */
  version: number;
}

export interface Customer {
  sub: string;
  email: string;
}

export interface OrderFilter {
  status?: OrderStatus;
  from?: string;
  to?: string;
}

export interface StoreOptions {
  publicUrl: string;
  now?: () => Date;
  schedule?: (task: () => void, delayMs: number) => void;
}

const SLUG_PATTERN = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const SKU_PATTERN = /^[A-Z0-9]+(?:-[A-Z0-9]+)*$/;

/** Runs a shared parser and answers 400 with its message when the input breaks a rule. */
const parsed = <T>(parse: (value: unknown) => T, value: unknown): T => {
  try {
    return parse(value);
  } catch (error) {
    if (error instanceof InvalidInput) throw badRequest(error.message);
    throw error;
  }
};

const validateProductInput = (input: ProductInput): void => {
  if (!SLUG_PATTERN.test(input.slug)) throw badRequest("slug must be lowercase words separated by dashes");
  if (!SKU_PATTERN.test(input.sku)) throw badRequest("sku must be uppercase words separated by dashes");
  if (input.categorySlugs.length === 0) throw badRequest("categorySlugs needs at least one category");
  if (!input.name.trim()) throw badRequest("name is required");
  if (!Number.isInteger(input.priceAmount) || input.priceAmount < 0) {
    throw badRequest("priceAmount must be a non-negative integer in minor units");
  }
  if (input.currency !== CURRENCY) throw badRequest(`Only ${CURRENCY} is supported`);
};

export const createStore = (options: StoreOptions) => {
  const now = options.now ?? (() => new Date());
  const schedule = options.schedule ?? ((task, delayMs) => void setTimeout(task, delayMs));

  const categories = new Map<string, Category>(SEED_CATEGORIES.map((c) => [c.slug, c]));
  const products = new Map<string, ProductRecord>();
  const carts = new Map<string, Map<string, number>>();
  const orders = new Map<string, Order>();
  const idempotency = new Map<string, string>();
  /** Where the payment page sends the shopper back to, by order ID. */
  const returnUrls = new Map<string, string>();
  const pickJobs = new Map<string, PickJob>();
  let orderSequence = 100000;

  /** Seed photos by the slug in their URL, for the /images/{slug}.jpg endpoint. */
  const photoSources = new Map<string, string>();

  const imageFor = (slug: string, name: string): ProductImage[] => [
    { url: `${options.publicUrl}/images/${slug}.svg`, alt: name },
  ];

  for (const { photo, ...seed } of SEED_PRODUCTS) {
    let images = imageFor(seed.slug, seed.name);
    if (photo) {
      photoSources.set(seed.slug, photo.thumbnailUrl);
      const { creator, license, licenseUrl, sourceUrl } = photo;
      images = [{ url: `${options.publicUrl}/images/${seed.slug}.jpg`, alt: seed.name, credit: { creator, license, licenseUrl, sourceUrl } }];
    }
    products.set(seed.id, { ...seed, images, reserved: 0, version: 0 });
  }

  /** What the shopper pays: the list price less any sale discount. */
  const salePrice = (record: ProductRecord): number =>
    record.discountPercent ? applyDiscount(record.priceAmount, record.discountPercent) : record.priceAmount;

  const toProduct = (record: ProductRecord): EditableProduct => ({
    id: record.id,
    slug: record.slug,
    sku: record.sku,
    name: record.name,
    description: record.description,
    images: record.images,
    price: { amount: salePrice(record), currency: CURRENCY },
    compareAtPrice: record.discountPercent ? { amount: record.priceAmount, currency: CURRENCY } : null,
    attributes: record.attributes,
    categories: record.categorySlugs.flatMap((slug) => categories.get(slug) ?? []),
    stockAvailable: record.onHand - record.reserved,
    version: record.version,
  });

  const requireProduct = (id: string): ProductRecord => {
    const record = products.get(id);
    if (!record) throw notFound(`Product ${id}`);
    return record;
  };

  const requireOrder = (id: string): Order => {
    const order = orders.get(id);
    if (!order) throw notFound(`Order ${id}`);
    return order;
  };

  const transition = (order: Order, status: OrderStatus, detail?: string): void => {
    const at = now().toISOString();
    order.status = status;
    order.updatedAt = at;
    order.history.push(detail ? { status, at, detail } : { status, at });
  };

  const releaseStock = (order: Order): void => {
    for (const line of order.lines) {
      const record = products.get(line.productId);
      if (record) record.reserved = Math.max(0, record.reserved - line.quantity);
    }
  };

  const cartFor = (sub: string): Map<string, number> => {
    let cart = carts.get(sub);
    if (!cart) {
      cart = new Map();
      carts.set(sub, cart);
    }
    return cart;
  };

  const getCart = (sub: string): Cart => {
    const lines = [...cartFor(sub)].flatMap(([productId, quantity]) => {
      const record = products.get(productId);
      if (!record) return [];
      const unitPrice = { amount: salePrice(record), currency: CURRENCY };
      return [
        {
          productId,
          slug: record.slug,
          name: record.name,
          quantity,
          unitPrice,
          lineTotal: multiplyMoney(unitPrice, quantity),
          stockAvailable: record.onHand - record.reserved,
        },
      ];
    });
    return {
      lines,
      total: sumMoney(lines.map((line) => line.lineTotal), CURRENCY),
      itemCount: lines.reduce((count, line) => count + line.quantity, 0),
    };
  };

  return {
    /** Where to download the photo for /images/{slug}.jpg, if the product has one. */
    photoSourceFor: (slug: string): string | undefined => photoSources.get(slug),

    // ---- catalog-service (GraphQL) ----
    listCategories: (): Category[] => [...categories.values()],

    listProducts: (categorySlug?: string | null, first = 50): Product[] =>
      [...products.values()]
        .filter((record) => !categorySlug || record.categorySlugs.includes(categorySlug))
        .slice(0, first)
        .map(toProduct),

    getProductBySlug: (slug: string): Product | null => {
      const record = [...products.values()].find((candidate) => candidate.slug === slug);
      return record ? toProduct(record) : null;
    },

    productsByIds: (ids: string[]): EditableProduct[] =>
      ids.flatMap((id) => {
        const record = products.get(id);
        return record ? [toProduct(record)] : [];
      }),

    createProduct: (input: ProductInput): EditableProduct => {
      validateProductInput(input);
      if ([...products.values()].some((record) => record.slug === input.slug)) {
        throw conflict(`A product with slug ${input.slug} already exists`);
      }
      const id = `prod-${randomUUID().slice(0, 8)}`;
      const record: ProductRecord = {
        ...input,
        id,
        images: input.images.length > 0 ? input.images : imageFor(input.slug, input.name),
        onHand: 0,
        reserved: 0,
        version: 0,
      };
      products.set(id, record);
      return toProduct(record);
    },

    updateProduct: (id: string, input: ProductInput, expectedVersion?: unknown): EditableProduct => {
      validateProductInput(input);
      const record = requireProduct(id);
      if (expectedVersion != null && expectedVersion !== record.version) {
        throw conflict(
          "Nothing was saved: someone else changed this product after you opened it. Reload the page to get the latest version, then make your changes again",
        );
      }
      const clash = [...products.values()].find((other) => other.slug === input.slug && other.id !== id);
      if (clash) throw conflict(`A product with slug ${input.slug} already exists`);
      Object.assign(record, {
        slug: input.slug,
        sku: input.sku,
        name: input.name,
        description: input.description,
        priceAmount: input.priceAmount,
        categorySlugs: input.categorySlugs,
        attributes: input.attributes,
        images: input.images.length > 0 ? input.images : imageFor(input.slug, input.name),
        version: record.version + 1,
      });
      return toProduct(record);
    },

    // ---- inventory-service (admin) ----
    getStock: (productId: string) => {
      const { onHand, reserved } = requireProduct(productId);
      return { productId, onHand, reserved, available: onHand - reserved };
    },
    setStock: (productId: string, onHand: unknown, expectedOnHand?: unknown) => {
      if (!Number.isInteger(onHand) || (onHand as number) < 0) throw badRequest("onHand must be a non-negative integer");
      const record = requireProduct(productId);
      if (expectedOnHand != null && expectedOnHand !== record.onHand) {
        throw conflict(`Nothing was saved: units on hand changed from ${expectedOnHand} to ${record.onHand} in the meantime. Count again`);
      }
      if ((onHand as number) < record.reserved) {
        throw conflict(`onHand cannot drop below the ${record.reserved} reserved units`);
      }
      record.onHand = onHand as number;
      return { productId, onHand: record.onHand, reserved: record.reserved, available: record.onHand - record.reserved };
    },

    // ---- order-service: cart ----
    getCart,

    addToCart: (sub: string, productId: unknown, quantity: unknown): Cart => {
      const qty = parsed(parseQuantity, quantity);
      if (typeof productId !== "string") throw badRequest("productId is required");
      requireProduct(productId);
      const cart = cartFor(sub);
      cart.set(productId, Math.min(MAX_LINE_QUANTITY, (cart.get(productId) ?? 0) + qty));
      return getCart(sub);
    },

    setCartQuantity: (sub: string, productId: string, quantity: unknown): Cart => {
      const qty = parsed(parseQuantity, quantity);
      const cart = cartFor(sub);
      if (!cart.has(productId)) throw notFound(`Cart line ${productId}`);
      cart.set(productId, qty);
      return getCart(sub);
    },

    removeCartLine: (sub: string, productId: string): Cart => {
      cartFor(sub).delete(productId);
      return getCart(sub);
    },

    // ---- order-service: checkout (gRPC ReserveStock is synchronous) ----
    checkout: (
      customer: Customer,
      idempotencyKey: string,
      shippingAddress: unknown,
      returnUrl: string,
    ): CheckoutResult => {
      const previous = idempotency.get(`${customer.sub}:${idempotencyKey}`);
      if (previous) {
        return { order: requireOrder(previous) };
      }
      const address = parsed(parseShippingAddress, shippingAddress);
      const cart = getCart(customer.sub);
      if (cart.lines.length === 0) throw badRequest("The cart is empty");

      // Reserve all lines or none. Node runs this synchronously, so two shoppers racing for the
      // last unit cannot both pass the check: the same guarantee the inventory DB lock gives.
      const short = cart.lines.filter((line) => line.quantity > line.stockAvailable);
      if (short.length > 0) {
        throw conflict(`Not enough stock for: ${short.map((line) => line.name).join(", ")}`);
      }
      for (const line of cart.lines) requireProduct(line.productId).reserved += line.quantity;

      const at = now().toISOString();
      orderSequence += 1;
      const order: Order = {
        id: randomUUID(),
        number: `SO-${orderSequence}`,
        customerId: customer.sub,
        customerEmail: customer.email,
        status: "PLACED",
        createdAt: at,
        updatedAt: at,
        lines: cart.lines.map((line) => ({
          productId: line.productId,
          name: line.name,
          quantity: line.quantity,
          unitPrice: line.unitPrice,
        })),
        total: cart.total,
        shippingAddress: address,
        history: [{ status: "PLACED", at }],
      };
      transition(order, "STOCK_RESERVED");
      orders.set(order.id, order);
      returnUrls.set(order.id, returnUrl);
      idempotency.set(`${customer.sub}:${idempotencyKey}`, order.id);
      carts.delete(customer.sub);
      // Like order-service: no nextAction here; the payment page comes from getPaymentFor (ADR 0005).
      return { order };
    },

    // ---- order-service: orders ----
    listOrdersFor: (sub: string): Order[] =>
      [...orders.values()].filter((order) => order.customerId === sub).sort(newestFirst),

    /** Customers only see their own orders; anything else is reported as not found. */
    getOrderFor: (sub: string, orderId: string): Order => {
      const order = orders.get(orderId);
      if (!order || order.customerId !== sub) throw notFound(`Order ${orderId}`);
      return order;
    },

    listAllOrders: (filter: OrderFilter): Order[] =>
      [...orders.values()]
        .filter((order) => !filter.status || order.status === filter.status)
        .filter((order) => !filter.from || order.createdAt.slice(0, 10) >= filter.from)
        .filter((order) => !filter.to || order.createdAt.slice(0, 10) <= filter.to)
        .sort(newestFirst),

    getOrder: requireOrder,

    // ---- payment-service ----
    /** The shopper's view of an order's payment, as GET /v1/payments/{orderId} gives it. Other shoppers' orders: 404. */
    getPaymentFor: (sub: string, orderId: string): Payment => {
      const order = orders.get(orderId);
      if (!order || order.customerId !== sub) throw notFound(`Payment for order ${orderId}`);
      const base = { orderId: order.id, amount: order.total };
      switch (order.status) {
        case "PLACED":
          return { ...base, status: "PENDING" };
        case "STOCK_RESERVED":
          return { ...base, status: "AWAITING_SHOPPER", nextAction: paymentAction(order.id) };
        case "PAYMENT_FAILED":
          return { ...base, status: "FAILED", failureReason: "DECLINED" };
        case "CANCELLED":
          return { ...base, status: "FAILED", failureReason: "EXPIRED" };
        default:
          return { ...base, status: "CAPTURED" };
      }
    },

    // provider webhook outcome
    completePayment: (orderId: string, approved: boolean): Order => {
      const order = requireOrder(orderId);
      if (order.status !== "STOCK_RESERVED") return order; // duplicate webhook: idempotent
      if (!approved) {
        transition(order, "PAYMENT_FAILED", "Card declined by the payment provider (test mode)");
        releaseStock(order); // compensation on payment.failed
        return order;
      }
      transition(order, "PAYMENT_CAPTURED");
      const job: PickJob = {
        id: randomUUID(),
        orderId: order.id,
        orderNumber: order.number,
        status: "OPEN",
        createdAt: now().toISOString(),
        lines: order.lines.map((line) => ({
          productId: line.productId,
          sku: products.get(line.productId)?.sku ?? "",
          name: line.name,
          quantity: line.quantity,
        })),
        shippingAddress: order.shippingAddress,
      };
      pickJobs.set(job.id, job);
      return order;
    },

    // ---- fulfillment-service ----
    listPickJobs: (): PickJob[] =>
      [...pickJobs.values()]
        .filter((job) => job.status !== "PACKED")
        .sort((a, b) => a.createdAt.localeCompare(b.createdAt)),

    claimPickJob: (jobId: string, worker: string): PickJob => {
      const job = pickJobs.get(jobId);
      if (!job) throw notFound(`Pick job ${jobId}`);
      if (job.status === "PACKED") throw conflict("This job is already packed");
      if (job.claimedBy && job.claimedBy !== worker) throw conflict("Another worker has claimed this job");
      job.status = "CLAIMED";
      job.claimedBy = worker;
      return job;
    },

    releasePickJob: (jobId: string, user: string, admin: boolean): PickJob => {
      const job = pickJobs.get(jobId);
      if (!job) throw notFound(`Pick job ${jobId}`);
      if (job.status === "PACKED") throw conflict("This job is already packed");
      if (job.claimedBy && job.claimedBy !== user && !admin) throw conflict("Another worker has claimed this job");
      job.status = "OPEN";
      delete job.claimedBy;
      return job;
    },

    markPacked: (jobId: string, worker: string): PickJob => {
      const job = pickJobs.get(jobId);
      if (!job) throw notFound(`Pick job ${jobId}`);
      if (job.status === "PACKED") return job;
      if (job.claimedBy !== worker) throw conflict("Claim the job before marking it packed");
      job.status = "PACKED";
      const order = requireOrder(job.orderId);
      for (const line of order.lines) {
        const record = products.get(line.productId);
        if (record) {
          record.onHand -= line.quantity;
          record.reserved = Math.max(0, record.reserved - line.quantity);
        }
      }
      transition(order, "PACKED");
      // label.request → Logic App → PostNord sandbox → fulfillment.shipped
      schedule(() => {
        if (order.status !== "PACKED") return;
        const tracking = `PN${order.number.replace(/\D/g, "")}SE`;
        order.trackingNumber = tracking;
        order.trackingUrl = `https://tracking.postnord.com/se/?id=${tracking}`;
        transition(order, "SHIPPED", "Label created with PostNord (sandbox)");
      }, LABEL_DELAY_MS);
      return job;
    },

    // ---- saga timeout job ----
    sweepStuckOrders: (): number => {
      const cutoff = now().getTime() - SAGA_TIMEOUT_MS;
      let cancelled = 0;
      for (const order of orders.values()) {
        const waiting = order.status === "PLACED" || order.status === "STOCK_RESERVED";
        if (waiting && new Date(order.updatedAt).getTime() < cutoff) {
          transition(order, "CANCELLED", "No payment within 15 minutes; stock released");
          releaseStock(order);
          cancelled += 1;
        }
      }
      return cancelled;
    },
  };

  function paymentAction(orderId: string): Payment["nextAction"] {
    const url = new URL(`${options.publicUrl}/klarna-test/pay`);
    url.searchParams.set("orderId", orderId);
    url.searchParams.set("returnUrl", returnUrls.get(orderId) ?? "");
    return { type: "redirect", url: url.toString() };
  }
};

const newestFirst = (a: Order, b: Order): number => b.createdAt.localeCompare(a.createdAt);

export type Store = ReturnType<typeof createStore>;
