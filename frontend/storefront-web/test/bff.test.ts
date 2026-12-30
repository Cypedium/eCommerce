import type { Cart, Product, ProductSummary, SessionUser } from "@shop/shared";
import { beforeAll, beforeEach, describe, expect, it } from "vitest";
import {
  ADA,
  ADMIN_WEB,
  ANNA,
  API,
  awaitingShopper,
  createBff,
  createBrowser,
  installNitroGlobals,
  ISSUER,
  PAYMENT_PAGE,
  product,
  resetUpstream,
  sessionRecords,
  SITE,
  upstream,
  WILMA,
} from "./support/bff";

type Handler = Awaited<ReturnType<typeof createBff>>;
let handler: Handler;
let browser: ReturnType<typeof createBrowser>;

beforeAll(async () => {
  installNitroGlobals();
  handler = await createBff();
});

beforeEach(() => {
  resetUpstream();
  browser = createBrowser(handler);
});

const session = async () => (await browser.readJson<{ user: SessionUser | null }>(await browser.request("GET", "/api/session"))).user;
const cart = async (response: Response) => browser.readJson<Cart>(response);
const checkoutCall = () => upstream.calls.findLast((call) => call.url === `${API}/v1/checkout`);
const KEY = "6f1c1c55-2d0e-4c5c-9e0e-3d7c6b3e7f10";
const ADDRESS = { fullName: "Anna", street: "Storgatan 1", postalCode: "111 22", city: "Stockholm", country: "SE", email: ANNA.email };

describe("BFF sign-in", () => {
  it("starts signed out with only an HttpOnly session cookie", async () => {
    const response = await browser.request("GET", "/api/session");
    expect(await response.json()).toEqual({ user: null });
    const cookie = response.headers.getSetCookie().join(";");
    expect(cookie).toMatch(/shop_session=/);
    expect(cookie).toMatch(/HttpOnly/i);
    expect(cookie).toMatch(/SameSite=Lax/i);
  });

  it("signs in with Authorization Code + PKCE and returns to a safe page", async () => {
    const login = await browser.request("GET", "/auth/login?returnTo=%2Fcheckout");
    expect(login.status).toBe(302);
    const authorize = new URL(login.headers.get("location")!);
    expect(authorize.origin + authorize.pathname).toBe(`${ISSUER}/authorize`);
    expect(authorize.searchParams.get("code_challenge_method")).toBe("S256");
    expect(authorize.searchParams.get("redirect_uri")).toBe(`${SITE}/auth/callback`);

    const code = "code-1";
    upstream.codes.set(code, { user: ANNA, nonce: authorize.searchParams.get("nonce")! });
    const callback = await browser.request("GET", `/auth/callback?code=${code}&state=${authorize.searchParams.get("state")}`);
    expect(callback.status).toBe(302);
    expect(callback.headers.get("location")).toBe("/checkout");
    expect(await session()).toEqual({ sub: ANNA.sub, email: ANNA.email, name: ANNA.name, roles: ["customer"] });
  });

  it("sends warehouse staff to the pick queue in admin-web after sign-in", async () => {
    const callback = await browser.signIn(WILMA, "/checkout");
    expect(callback.headers.get("location")).toBe(`${ADMIN_WEB}/warehouse`);
    // The shop keeps no session for them: after signing out in admin-web, the shop is signed out too.
    expect(await session()).toBeNull();
  });

  it("sends admins to the orders page in admin-web after sign-in", async () => {
    const callback = await browser.signIn(ADA, "/checkout");
    expect(callback.headers.get("location")).toBe(`${ADMIN_WEB}/orders`);
    expect(await session()).toBeNull();
  });

  it("never redirects off-site after sign-in", async () => {
    const callback = await browser.signIn(ANNA, "https://evil.test/phish");
    expect(callback.headers.get("location")).toBe("/");
  });

  it("gives the session a new ID after sign-in (session fixation)", async () => {
    await browser.request("GET", "/api/session");
    const before = browser.jar.get("shop_session");
    await browser.signIn(ANNA);
    expect(browser.jar.get("shop_session")).not.toBe(before);
    expect(sessionRecords().size).toBe(1);
  });

  it("keeps tokens on the server, never in the cookie or the session response", async () => {
    await browser.signIn(ANNA);
    const body = await (await browser.request("GET", "/api/session")).text();
    expect(body).not.toMatch(/access-|refresh-/);
    expect(browser.jar.get("shop_session")).not.toMatch(/access-|refresh-/);
  });

  it.each([
    ["a wrong state", (state: string) => `/auth/callback?code=code-cust-anna&state=${state}x`],
    ["a provider error", (state: string) => `/auth/callback?code=code-cust-anna&state=${state}&error=access_denied`],
    ["no code", (state: string) => `/auth/callback?state=${state}`],
  ])("rejects a callback with %s", async (_name, url) => {
    const login = await browser.request("GET", "/auth/login");
    const state = new URL(login.headers.get("location")!).searchParams.get("state")!;
    const response = await browser.request("GET", url(state));
    expect(response.status).toBe(400);
    expect(await session()).toBeNull();
  });

  it("rejects a callback without a login in progress", async () => {
    expect((await browser.request("GET", "/auth/callback?code=c&state=s")).status).toBe(400);
  });

  it("moves the guest cart into the shopper's cart on sign-in", async () => {
    await browser.request("POST", "/api/cart/items", { productId: "p1", quantity: 2 });
    await browser.request("POST", "/api/cart/items", { productId: "gone", quantity: 1 });
    await browser.signIn(ANNA);
    const shopperCart = await cart(await browser.request("GET", "/api/cart"));
    expect(shopperCart.lines.map((line) => [line.productId, line.quantity])).toEqual([["p1", 2]]);
  });

  it("signs out: clears the server session and sends the browser to the provider's logout", async () => {
    await browser.signIn(ANNA);
    const logout = await browser.request("POST", "/auth/logout");
    expect(logout.status).toBe(303);
    const location = new URL(logout.headers.get("location")!);
    expect(location.origin + location.pathname).toBe(`${ISSUER}/logout`);
    expect(location.searchParams.get("post_logout_redirect_uri")).toBe(`${SITE}/`);
    expect(location.searchParams.get("id_token_hint")).toBeTruthy();
    expect(sessionRecords().size).toBe(0);
    expect(await session()).toBeNull();
  });
});

describe("BFF token refresh", () => {
  it("refreshes an access token that is about to expire", async () => {
    upstream.tokenTtlS = 10;
    await browser.signIn(ANNA);
    const before = upstream.issued;
    expect(await session()).toMatchObject({ sub: ANNA.sub });
    expect(upstream.issued).toBe(before + 1);
  });

  it("refreshes once for parallel requests from one browser", async () => {
    upstream.tokenTtlS = 10;
    await browser.signIn(ANNA);
    upstream.tokenTtlS = 300;
    upstream.tokenDelayMs = 20;
    const before = upstream.issued;
    const [user, cartResponse] = await Promise.all([session(), browser.request("GET", "/api/cart")]);
    expect(upstream.issued).toBe(before + 1);
    expect(user).toMatchObject({ sub: ANNA.sub });
    expect(cartResponse.status).toBe(200);
  });

  it("signs out locally when the refresh token is refused", async () => {
    upstream.tokenTtlS = 10;
    await browser.signIn(ANNA);
    upstream.revokedRefreshTokens.add(`refresh-${ANNA.sub}`);
    expect(await session()).toBeNull();
  });

  it("signs out locally when the API rejects the shopper's token", async () => {
    await browser.signIn(ANNA);
    upstream.rejectedTokens.add(`access-${upstream.issued}`);
    expect((await browser.request("GET", "/api/orders")).status).toBe(401);
    expect(await session()).toBeNull();
  });
});

describe("BFF catalog", () => {
  it("reads the catalog with the BFF's own client-credentials token when signed out", async () => {
    const products = await browser.readJson<ProductSummary[]>(await browser.request("GET", "/api/catalog/products?category=kitchen"));
    expect(products.map((item) => item.id)).toEqual(["p1", "p2"]);
    const graphqlCall = upstream.calls.find((call) => call.url.endsWith("/catalog/graphql"));
    expect(graphqlCall?.authorization).toMatch(/^Bearer access-/);
    expect(graphqlCall?.body).toMatchObject({ operationName: "ProductSummaries", variables: { categorySlug: "kitchen" } });
  });

  it("lists product summaries, without attributes, categories or photo credits", async () => {
    upstream.products = [
      {
        ...product("p1"),
        images: [{ url: "/p1.jpg", alt: "P1", credit: { creator: "C", license: "CC BY", licenseUrl: "l", sourceUrl: "s" } }],
        attributes: [{ name: "Material", value: "Steel" }],
        categories: [{ id: "c1", slug: "kitchen", name: "Kitchen" }],
      },
    ];
    const [summary] = await browser.readJson<ProductSummary[]>(await browser.request("GET", "/api/catalog/products"));
    expect(summary).toEqual({
      id: "p1",
      slug: "p1",
      sku: "P1",
      name: "Product p1",
      description: "",
      price: { amount: 10000, currency: "SEK" },
      compareAtPrice: null,
      stockAvailable: 10,
      image: { url: "/p1.jpg", alt: "P1" },
    });
  });

  it("lists whole products with ?view=full, cached apart from the summaries", async () => {
    await browser.request("GET", "/api/catalog/products");
    const full = await browser.readJson<Product[]>(await browser.request("GET", "/api/catalog/products?view=full"));
    expect(full[0]).toHaveProperty("attributes");
    expect(full[0]).toHaveProperty("images");
    await browser.request("GET", "/api/catalog/products?view=full");
    const operations = upstream.calls.filter((call) => call.url.endsWith("/catalog/graphql")).map((call) => (call.body as { operationName: string }).operationName);
    expect(operations).toEqual(["ProductSummaries", "Products"]);
  });

  it("uses the BFF's own token even when signed in, so one cached answer serves everyone", async () => {
    await browser.signIn(ANNA);
    const shopperToken = `Bearer access-${upstream.issued}`;
    await browser.request("GET", "/api/catalog/categories");
    const graphqlCall = upstream.calls.at(-1);
    expect(graphqlCall).toMatchObject({ body: { operationName: "Categories" } });
    expect(graphqlCall?.authorization).toMatch(/^Bearer access-/);
    expect(graphqlCall?.authorization).not.toBe(shopperToken);
  });

  it("answers repeated reads from the cache, per query", async () => {
    await browser.request("GET", "/api/catalog/products");
    await browser.request("GET", "/api/catalog/products");
    await browser.request("GET", "/api/catalog/products?category=kitchen");
    await browser.request("GET", "/api/catalog/products/p1");
    await browser.request("GET", "/api/catalog/products/p1");
    const operations = upstream.calls.filter((call) => call.url.endsWith("/catalog/graphql")).map((call) => call.body);
    expect(operations).toEqual([
      expect.objectContaining({ operationName: "ProductSummaries", variables: expect.objectContaining({ categorySlug: null }) }),
      expect.objectContaining({ operationName: "ProductSummaries", variables: expect.objectContaining({ categorySlug: "kitchen" }) }),
      expect.objectContaining({ operationName: "Product", variables: { slug: "p1" } }),
    ]);
  });

  it("does not cache a missing product", async () => {
    await browser.request("GET", "/api/catalog/products/missing");
    upstream.products.push({ ...upstream.products[0]!, id: "missing", slug: "missing" });
    expect((await browser.request("GET", "/api/catalog/products/missing")).status).toBe(200);
  });

  it("shares one client-credentials token between parallel first reads", async () => {
    upstream.tokenDelayMs = 20;
    const before = upstream.issued;
    await Promise.all([browser.request("GET", "/api/catalog/categories"), browser.request("GET", "/api/catalog/products")]);
    expect(upstream.issued).toBe(before + 1);
  });

  it("renews a rejected BFF token and retries, without signing the shopper out", async () => {
    await browser.signIn(ANNA);
    await browser.request("GET", "/api/catalog/categories");
    upstream.rejectedTokens.add(upstream.calls.at(-1)!.authorization!.replace(/^Bearer /, ""));
    const response = await browser.request("GET", "/api/catalog/products");
    expect(response.status).toBe(200);
    expect(await session()).toMatchObject({ sub: ANNA.sub });
  });

  it("retries a rejected BFF token only once", async () => {
    upstream.rejectedTokens = { has: () => true } as unknown as Set<string>;
    const before = upstream.issued;
    expect((await browser.request("GET", "/api/catalog/products")).status).toBe(401);
    expect(upstream.issued).toBe(before + 2);
  });

  it("returns one product, or 404 when it does not exist", async () => {
    expect((await browser.readJson<Product>(await browser.request("GET", "/api/catalog/products/p2"))).id).toBe("p2");
    expect((await browser.request("GET", "/api/catalog/products/missing")).status).toBe(404);
  });

  it("returns the categories", async () => {
    const categories = await browser.readJson<{ slug: string }[]>(await browser.request("GET", "/api/catalog/categories"));
    expect(categories.map((category) => category.slug)).toEqual(["kitchen"]);
  });
});

describe("BFF guest cart", () => {
  it("adds, updates and removes lines, priced from the catalog", async () => {
    let current = await cart(await browser.request("POST", "/api/cart/items", { productId: "p1", quantity: 2 }));
    expect(current).toMatchObject({ itemCount: 2, total: { amount: 20000 } });
    current = await cart(await browser.request("POST", "/api/cart/items", { productId: "p2", quantity: 1 }));
    current = await cart(await browser.request("PATCH", "/api/cart/items/p1", { quantity: 5 }));
    expect(current.lines.map((line) => [line.productId, line.quantity])).toEqual([["p1", 5], ["p2", 1]]);
    current = await cart(await browser.request("DELETE", "/api/cart/items/p1"));
    expect(current).toMatchObject({ itemCount: 1, total: { amount: 25000 } });
    expect((await cart(await browser.request("GET", "/api/cart"))).itemCount).toBe(1);
  });

  it("rejects a missing product ID and invalid quantities", async () => {
    expect((await browser.request("POST", "/api/cart/items", { quantity: 1 })).status).toBe(400);
    expect((await browser.request("POST", "/api/cart/items", { productId: "p1", quantity: 0 })).status).toBe(400);
    expect((await browser.request("PATCH", "/api/cart/items/p1", { quantity: "many" })).status).toBe(400);
  });

  it("explains a rejected body with a problem detail", async () => {
    const response = await browser.request("POST", "/api/cart/items", { productId: "p1", quantity: 100 });
    expect(response.status).toBe(400);
    expect((await response.json()).data).toEqual({
      title: "Bad request",
      status: 400,
      detail: "quantity must be a whole number from 1 to 99",
    });
  });

  it("blocks cross-site state changes (CSRF)", async () => {
    const response = await browser.request("POST", "/api/cart/items", { productId: "p1", quantity: 1 }, { origin: "https://evil.test" });
    expect(response.status).toBe(403);
    expect((await cart(await browser.request("GET", "/api/cart"))).itemCount).toBe(0);
  });
});

describe("BFF shopper cart, checkout and orders", () => {
  it("uses the order-service cart once signed in", async () => {
    await browser.signIn(ANNA);
    await browser.request("POST", "/api/cart/items", { productId: "p2", quantity: 1 });
    await browser.request("PATCH", "/api/cart/items/p2", { quantity: 3 });
    const current = await cart(await browser.request("GET", "/api/cart"));
    expect(current).toMatchObject({ itemCount: 3, total: { amount: 75000 } });
    const restCall = upstream.calls.find((call) => call.url === "http://apim.test/v1/cart/items");
    expect(restCall?.authorization).toMatch(/^Bearer access-/);
    expect((await cart(await browser.request("DELETE", "/api/cart/items/p2"))).itemCount).toBe(0);
  });

  it("passes problem details from the API through", async () => {
    await browser.signIn(ANNA);
    const response = await browser.request("POST", "/api/cart/items", { productId: "missing", quantity: 1 });
    expect(response.status).toBe(404);
  });

  it("checks out with an Idempotency-Key and the Klarna return URL", async () => {
    await browser.signIn(ANNA);
    const key = "6f1c1c55-2d0e-4c5c-9e0e-3d7c6b3e7f10";
    const address = { fullName: "Anna", street: "Storgatan 1", postalCode: "111 22", city: "Stockholm", country: "SE", email: ANNA.email };
    const response = await browser.request("POST", "/api/checkout", { idempotencyKey: key, shippingAddress: address });
    expect(response.status).toBe(200);
    expect(await response.json()).toMatchObject({ order: { id: "o-1" }, nextAction: { url: PAYMENT_PAGE } });
    expect(checkoutCall()?.body).toEqual({ shippingAddress: address, returnUrl: `${SITE}/checkout/complete` });
  });

  it("gets the payment page from payment-service with the shopper's token", async () => {
    await browser.signIn(ANNA);
    await browser.request("POST", "/api/checkout", { idempotencyKey: KEY, shippingAddress: ADDRESS });
    const paymentCall = upstream.calls.find((call) => call.url === `${API}/v1/payments/o-1`);
    expect(paymentCall?.authorization).toBe(checkoutCall()?.authorization);
  });

  it("sends the shopper to the order page when there is nothing left to pay", async () => {
    await browser.signIn(ANNA);
    upstream.payment = { ...awaitingShopper(), status: "FAILED", nextAction: undefined };
    const result = await browser.readJson<{ nextAction?: unknown }>(
      await browser.request("POST", "/api/checkout", { idempotencyKey: KEY, shippingAddress: ADDRESS }),
    );
    expect(result.nextAction).toBeUndefined();
  });

  it("passes a payment-service failure on, so the shopper can try again", async () => {
    await browser.signIn(ANNA);
    upstream.paymentStatus = 500;
    const response = await browser.request("POST", "/api/checkout", { idempotencyKey: KEY, shippingAddress: ADDRESS });
    expect(response.status).toBe(500);
  });

  it.each([
    [{ idempotencyKey: "not-a-uuid", shippingAddress: {} }],
    [{ idempotencyKey: "6f1c1c55-2d0e-4c5c-9e0e-3d7c6b3e7f10" }],
  ])("rejects an invalid checkout body %#", async (body) => {
    await browser.signIn(ANNA);
    expect((await browser.request("POST", "/api/checkout", body)).status).toBe(400);
  });

  it("checks the address with the form's rules before calling order-service", async () => {
    await browser.signIn(ANNA);
    const before = upstream.calls.length;
    const address = { fullName: "Anna", street: "Storgatan 1", postalCode: "11122x", city: "Stockholm", country: "SE", email: ANNA.email };
    const response = await browser.request("POST", "/api/checkout", { idempotencyKey: "6f1c1c55-2d0e-4c5c-9e0e-3d7c6b3e7f10", shippingAddress: address });
    expect(response.status).toBe(400);
    expect((await response.json()).data.detail).toBe("shippingAddress.postalCode: Enter a postal code like 111 22.");
    expect(upstream.calls.length).toBe(before);
  });

  it("sends a trimmed address and leaves out an empty phone", async () => {
    await browser.signIn(ANNA);
    const address = { fullName: " Anna ", street: "Storgatan 1", postalCode: "111 22", city: "Stockholm ", country: "SE", email: ANNA.email, phone: "" };
    await browser.request("POST", "/api/checkout", { idempotencyKey: "6f1c1c55-2d0e-4c5c-9e0e-3d7c6b3e7f10", shippingAddress: address });
    expect((checkoutCall()?.body as { shippingAddress: unknown }).shippingAddress).toEqual({
      fullName: "Anna",
      street: "Storgatan 1",
      postalCode: "111 22",
      city: "Stockholm",
      country: "SE",
      email: ANNA.email,
    });
  });

  it("lists and reads the shopper's orders", async () => {
    await browser.signIn(ANNA);
    expect((await browser.readJson<{ id: string }[]>(await browser.request("GET", "/api/orders"))).map((o) => o.id)).toEqual(["o-1"]);
    expect((await browser.readJson<{ id: string }>(await browser.request("GET", "/api/orders/o-1"))).id).toBe("o-1");
    expect((await browser.request("GET", "/api/orders/o-2")).status).toBe(404);
  });

  it("answers 401 to checkout and orders when signed out", async () => {
    expect((await browser.request("GET", "/api/orders")).status).toBe(401);
    expect((await browser.request("POST", "/api/checkout", {})).status).toBe(401);
  });

  it("answers 403 when an account without the customer role uses shopper endpoints", async () => {
    await browser.signIn({ ...ADA, roles: [] });
    expect((await browser.request("GET", "/api/orders")).status).toBe(403);
  });
});
