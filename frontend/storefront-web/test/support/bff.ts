/**
 * Runs the real BFF route handlers in an h3 app, with Nitro's auto-imports stubbed and a fake
 * identity provider + API behind `fetch`. No network, no Nuxt build.
 */
import type { Cart, Category, Order, Payment, Product } from "@shop/shared";
import { createApp, createRouter, toWebHandler, type EventHandler } from "h3";
import { vi } from "vitest";
import * as authUtils from "../../server/utils/auth";
import * as cartUtils from "../../server/utils/cart";
import * as catalogUtils from "../../server/utils/catalog";
import * as requestUtils from "../../server/utils/request";
import * as sessionUtils from "../../server/utils/session";

export const SITE = "http://shop.test";
export const ISSUER = "http://idp.test";
export const API = "http://apim.test";
export const ADMIN_WEB = "http://admin.test";

export const runtimeConfig = {
  apiBaseUrl: API,
  catalogGraphqlUrl: `${API}/catalog/graphql`,
  oidcIssuer: ISSUER,
  oidcClientId: "storefront-web",
  oidcClientSecret: "client-secret",
  oidcScope: "openid profile email offline_access",
  sessionPassword: "a-test-session-password-of-at-least-32-chars",
  sessionCookieSecure: false,
  adminWebUrl: ADMIN_WEB,
  public: { siteUrl: SITE },
};

/** Nitro storage stand-in: one in-memory map per mount. */
const stores = new Map<string, Map<string, unknown>>();
const useStorage = (name: string) => {
  if (!stores.has(name)) stores.set(name, new Map());
  const map = stores.get(name)!;
  return {
    getItem: async (key: string) => (map.has(key) ? structuredClone(map.get(key)) : null),
    setItem: async (key: string, value: unknown) => void map.set(key, structuredClone(value)),
    removeItem: async (key: string) => void map.delete(key),
  };
};
export const sessionRecords = () => stores.get("sessions") ?? new Map<string, unknown>();

// ---- fake identity provider ----

export interface FakeUser {
  sub: string;
  email: string;
  name: string;
  roles: string[];
}
export const ANNA: FakeUser = { sub: "cust-anna", email: "anna@example.test", name: "Anna", roles: ["customer"] };
export const ADA: FakeUser = { sub: "staff-admin", email: "admin@example.test", name: "Ada", roles: ["admin"] };
export const WILMA: FakeUser = { sub: "staff-warehouse", email: "warehouse@example.test", name: "Wilma", roles: ["warehouse"] };

const toJwt = (claims: Record<string, unknown>) =>
  `e30.${Buffer.from(JSON.stringify(claims)).toString("base64url")}.sig`;

// ---- fake API ----

export const product = (id: string, amount = 10000): Product => ({
  id,
  slug: id,
  sku: id.toUpperCase(),
  name: `Product ${id}`,
  description: "",
  images: [],
  price: { amount, currency: "SEK" },
  attributes: [],
  categories: [],
  stockAvailable: 10,
});
const CATEGORIES: Category[] = [{ id: "c1", slug: "kitchen", name: "Kitchen" }];

export interface Upstream {
  products: Product[];
  /** Shopper carts in the fake order-service, by access token. */
  carts: Map<string, { productId: string; quantity: number }[]>;
  /** Every call the BFF made, for assertions. */
  calls: { method: string; url: string; authorization?: string; body?: unknown }[];
  /** Access tokens the API rejects with 401. */
  rejectedTokens: Set<string>;
  /** Refresh tokens the identity provider refuses. */
  revokedRefreshTokens: Set<string>;
  /** Users waiting for their authorization code, by code. */
  codes: Map<string, { user: FakeUser; nonce: string }>;
  /** Seconds until each newly issued access token expires. */
  tokenTtlS: number;
  /** Delay before the identity provider answers a token request, so parallel requests really overlap. */
  tokenDelayMs: number;
  /** What payment-service answers for order o-1; null is 404 (order.placed not consumed yet). */
  payment: Payment | null;
  /** When set, payment-service fails with this status instead. */
  paymentStatus: number | undefined;
  issued: number;
}

export const upstream: Upstream = {
  products: [],
  carts: new Map(),
  calls: [],
  rejectedTokens: new Set(),
  revokedRefreshTokens: new Set(),
  codes: new Map(),
  tokenTtlS: 300,
  tokenDelayMs: 0,
  payment: null,
  paymentStatus: undefined,
  issued: 0,
};

export const PAYMENT_PAGE = "http://klarna.test/pay";
export const awaitingShopper = (): Payment => ({
  orderId: "o-1",
  status: "AWAITING_SHOPPER",
  amount: { amount: 0, currency: "SEK" },
  nextAction: { type: "redirect", url: PAYMENT_PAGE },
});

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": status >= 400 ? "application/problem+json" : "application/json" },
  });
const problem = (status: number, title: string) => json({ title, status }, status);

const cartOf = (token: string): Cart => {
  const lines = (upstream.carts.get(token) ?? []).map((line) => {
    const item = upstream.products.find((candidate) => candidate.id === line.productId)!;
    return {
      productId: line.productId,
      slug: item.slug,
      name: item.name,
      quantity: line.quantity,
      unitPrice: item.price,
      lineTotal: { amount: item.price.amount * line.quantity, currency: "SEK" },
      stockAvailable: item.stockAvailable,
    };
  });
  return {
    lines,
    total: { amount: lines.reduce((sum, line) => sum + line.lineTotal.amount, 0), currency: "SEK" },
    itemCount: lines.reduce((sum, line) => sum + line.quantity, 0),
  };
};

const order = (id: string): Order =>
  ({ id, status: "PLACED", lines: [], total: { amount: 0, currency: "SEK" }, history: [] }) as unknown as Order;

const tokenResponse = (extra: Record<string, unknown> = {}) => {
  upstream.issued += 1;
  return json({ access_token: `access-${upstream.issued}`, expires_in: upstream.tokenTtlS, ...extra });
};

const handleIdp = (url: URL, form: URLSearchParams): Response => {
  if (url.pathname === "/.well-known/openid-configuration") {
    return json({
      issuer: ISSUER,
      authorization_endpoint: `${ISSUER}/authorize`,
      token_endpoint: `${ISSUER}/token`,
      end_session_endpoint: `${ISSUER}/logout`,
    });
  }
  const grant = form.get("grant_type");
  if (grant === "client_credentials") return tokenResponse();
  if (grant === "refresh_token") {
    const refresh = form.get("refresh_token")!;
    return upstream.revokedRefreshTokens.has(refresh) ? problem(400, "invalid_grant") : tokenResponse();
  }
  if (grant === "authorization_code") {
    const pending = upstream.codes.get(form.get("code")!);
    if (!pending) return problem(400, "invalid_grant");
    upstream.codes.delete(form.get("code")!);
    const { user, nonce } = pending;
    const idToken = toJwt({
      iss: ISSUER,
      aud: runtimeConfig.oidcClientId,
      nonce,
      exp: Math.floor(Date.now() / 1000) + 300,
      sub: user.sub,
      email: user.email,
      name: user.name,
      roles: user.roles,
    });
    return tokenResponse({ refresh_token: `refresh-${user.sub}`, id_token: idToken });
  }
  return problem(404, "Not found");
};

const handleApi = (method: string, url: URL, token: string, body: Record<string, unknown>): Response => {
  if (upstream.rejectedTokens.has(token)) return problem(401, "Unauthorized");
  if (url.pathname === "/catalog/graphql") {
    const variables = (body.variables ?? {}) as Record<string, unknown>;
    switch (body.operationName) {
      case "Products":
      case "ProductSummaries":
        return json({ data: { products: upstream.products } });
      case "Product":
        return json({ data: { product: upstream.products.find((item) => item.slug === variables.slug) ?? null } });
      case "ProductsByIds":
        return json({
          data: { productsByIds: upstream.products.filter((item) => (variables.ids as string[]).includes(item.id)) },
        });
      case "Categories":
        return json({ data: { categories: CATEGORIES } });
      default:
        return json({ errors: [{ message: "Unknown operation" }] });
    }
  }
  const lines = upstream.carts.get(token) ?? [];
  const path = url.pathname.replace(/^\/v1/, "");
  const itemMatch = path.match(/^\/cart\/items\/(.+)$/);
  if (method === "GET" && path === "/cart") return json(cartOf(token));
  if (method === "POST" && path === "/cart/items") {
    const productId = body.productId as string;
    if (!upstream.products.some((item) => item.id === productId)) return problem(404, "Product not found");
    const existing = lines.find((line) => line.productId === productId);
    if (existing) existing.quantity += body.quantity as number;
    else lines.push({ productId, quantity: body.quantity as number });
    upstream.carts.set(token, lines);
    return json(cartOf(token));
  }
  if (itemMatch && method === "PATCH") {
    const line = lines.find((candidate) => candidate.productId === decodeURIComponent(itemMatch[1]!));
    if (line) line.quantity = body.quantity as number;
    return json(cartOf(token));
  }
  if (itemMatch && method === "DELETE") {
    upstream.carts.set(token, lines.filter((line) => line.productId !== decodeURIComponent(itemMatch[1]!)));
    return json(cartOf(token));
  }
  // Like order-service: the payment page comes from payment-service, not from checkout (ADR 0005).
  if (method === "POST" && path === "/checkout") return json({ order: order("o-1") }, 201);
  if (method === "GET" && path === "/payments/o-1" && upstream.paymentStatus) return problem(upstream.paymentStatus, "Payment failure");
  if (method === "GET" && path === "/payments/o-1") return upstream.payment ? json(upstream.payment) : problem(404, "Payment not found");
  if (method === "GET" && path === "/orders") return json([order("o-1")]);
  const orderMatch = path.match(/^\/orders\/(.+)$/);
  if (method === "GET" && orderMatch) return orderMatch[1] === "o-1" ? json(order("o-1")) : problem(404, "Order not found");
  return problem(404, "Not found");
};

const fakeFetch = async (input: string | URL | Request, init: RequestInit = {}): Promise<Response> => {
  const url = new URL(String(input));
  const method = (init.method ?? "GET").toUpperCase();
  const headers = (init.headers ?? {}) as Record<string, string>;
  const raw = init.body;
  const form = raw instanceof URLSearchParams ? raw : new URLSearchParams();
  const body = typeof raw === "string" ? (JSON.parse(raw) as Record<string, unknown>) : {};
  upstream.calls.push({ method, url: url.toString(), authorization: headers.authorization, body: typeof raw === "string" ? body : undefined });
  if (url.origin === ISSUER) {
    if (upstream.tokenDelayMs > 0 && url.pathname === "/token") await new Promise((resolve) => setTimeout(resolve, upstream.tokenDelayMs));
    return handleIdp(url, form);
  }
  if (url.origin === API) return handleApi(method, url, (headers.authorization ?? "").replace(/^Bearer /, ""), body);
  throw new Error(`Unexpected fetch to ${url}`);
};

// ---- app wiring ----

type Module = { default: EventHandler };
const ROUTES: [method: "get" | "post" | "patch" | "delete", path: string, load: () => Promise<Module>][] = [
  ["get", "/api/session", () => import("../../server/api/session.get")],
  ["get", "/api/cart", () => import("../../server/api/cart/index.get")],
  ["post", "/api/cart/items", () => import("../../server/api/cart/items.post")],
  ["patch", "/api/cart/items/:productId", () => import("../../server/api/cart/items/[productId].patch")],
  ["delete", "/api/cart/items/:productId", () => import("../../server/api/cart/items/[productId].delete")],
  ["get", "/api/catalog/categories", () => import("../../server/api/catalog/categories.get")],
  ["get", "/api/catalog/products", () => import("../../server/api/catalog/products.get")],
  ["get", "/api/catalog/products/:slug", () => import("../../server/api/catalog/products/[slug].get")],
  ["post", "/api/checkout", () => import("../../server/api/checkout.post")],
  ["get", "/api/orders", () => import("../../server/api/orders/index.get")],
  ["get", "/api/orders/:id", () => import("../../server/api/orders/[id].get")],
  ["get", "/auth/login", () => import("../../server/routes/auth/login.get")],
  ["get", "/auth/callback", () => import("../../server/routes/auth/callback.get")],
  ["post", "/auth/logout", () => import("../../server/routes/auth/logout.post")],
];

/** Installs Nitro's auto-imports as globals, the way the Nitro build does. */
export const installNitroGlobals = () => {
  vi.stubGlobal("useRuntimeConfig", () => runtimeConfig);
  vi.stubGlobal("useStorage", useStorage);
  vi.stubGlobal("fetch", fakeFetch);
  for (const [name, value] of Object.entries({ ...authUtils, ...cartUtils, ...catalogUtils, ...requestUtils, ...sessionUtils })) vi.stubGlobal(name, value);
};

/** Resets the fake services, storage, catalog cache and the BFF's token between tests. */
export const resetUpstream = (products: Product[] = [product("p1"), product("p2", 25000)]) => {
  stores.clear();
  catalogUtils.resetCatalog();
  Object.assign(upstream, {
    products,
    carts: new Map(),
    calls: [],
    rejectedTokens: new Set(),
    revokedRefreshTokens: new Set(),
    codes: new Map(),
    tokenTtlS: 300,
    tokenDelayMs: 0,
    payment: awaitingShopper(),
    paymentStatus: undefined,
  });
};

export const createBff = async () => {
  const app = createApp();
  app.use((await import("../../server/middleware/csrf")).default);
  const router = createRouter();
  for (const [method, path, load] of ROUTES) router[method](path, (await load()).default);
  app.use(router);
  const handler = toWebHandler(app);
  return handler;
};

/** A browser with a cookie jar, talking to the BFF. */
export const createBrowser = (handler: (request: Request) => Promise<Response>) => {
  const jar = new Map<string, string>();

  const request = async (method: string, path: string, body?: unknown, headers: Record<string, string> = {}) => {
    const cookie = [...jar].map(([name, value]) => `${name}=${value}`).join("; ");
    const response = await handler(
      new Request(`${SITE}${path}`, {
        method,
        headers: {
          ...(cookie ? { cookie } : {}),
          ...(body === undefined ? {} : { "content-type": "application/json" }),
          ...(method === "GET" ? {} : { origin: SITE }),
          ...headers,
        },
        body: body === undefined ? undefined : JSON.stringify(body),
        redirect: "manual",
      }),
    );
    for (const setCookie of response.headers.getSetCookie()) {
      const [pair] = setCookie.split(";");
      const [name, ...rest] = pair!.split("=");
      const value = rest.join("=");
      if (!value || /max-age=0|expires=thu, 01 jan 1970/i.test(setCookie)) jar.delete(name!);
      else jar.set(name!, value);
    }
    return response;
  };

  const readJson = async <T>(response: Response): Promise<T> => (await response.json()) as T;

  /** Runs the full sign-in: /auth/login → identity provider → /auth/callback. */
  const signIn = async (user: FakeUser, returnTo = "/orders") => {
    const login = await request("GET", `/auth/login?returnTo=${encodeURIComponent(returnTo)}`);
    const authorize = new URL(login.headers.get("location")!);
    const code = `code-${user.sub}`;
    upstream.codes.set(code, { user, nonce: authorize.searchParams.get("nonce")! });
    return request("GET", `/auth/callback?code=${code}&state=${authorize.searchParams.get("state")}`);
  };

  return { request, readJson, signIn, jar };
};
