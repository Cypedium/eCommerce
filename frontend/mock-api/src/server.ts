import { mkdir, readFile, writeFile } from "node:fs/promises";
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { formatMoney, ORDER_STATUSES, type ImageCredit, type OrderStatus, type ProductImage, type ProductInput, type Role } from "@shop/shared";
import { peekIssuer, type ExternalIssuer } from "./external-issuer.ts";
import { createOidc, isLocalUrl, type TokenClaims } from "./oidc.ts";
import { badRequest, notFound, ProblemError } from "./problem.ts";
import { createStore } from "./store.ts";

export interface MockApiOptions {
  publicUrl: string;
  allowedOrigins: string[];
  /** Where downloaded product photos are kept. Defaults to mock-api/.cache/images. */
  imageCacheDir?: string;
  /** Downloads a photo. Replaced in tests so they never touch the network. */
  fetchImage?: (url: string) => Promise<Buffer>;
  /** A real identity provider (local Keycloak) whose access tokens the API also accepts. */
  externalIssuer?: ExternalIssuer;
}

const DEFAULT_IMAGE_CACHE = fileURLToPath(new URL("../.cache/images/", import.meta.url));
const IMAGE_FETCH_TIMEOUT_MS = 15_000;

const downloadImage = async (url: string): Promise<Buffer> => {
  const response = await fetch(url, {
    headers: { "user-agent": "ecommerce-mock-api (local development)" },
    signal: AbortSignal.timeout(IMAGE_FETCH_TIMEOUT_MS),
  });
  if (!response.ok) throw new Error(`Photo download failed with ${response.status}`);
  return Buffer.from(await response.arrayBuffer());
};

/** Content type from the file's first bytes (Openverse thumbnails are JPEG, PNG or WebP). */
const imageType = (bytes: Buffer): string => {
  if (bytes.subarray(0, 4).toString("hex") === "89504e47") return "image/png";
  if (bytes.subarray(0, 4).toString() === "RIFF" && bytes.subarray(8, 12).toString() === "WEBP") return "image/webp";
  return "image/jpeg";
};

const MAX_BODY_BYTES = 1_000_000;
const SSO_COOKIE = "mock_sso";

const escapeHtml = (value: string): string =>
  value.replace(/[&<>"']/g, (char) => `&#${char.charCodeAt(0)};`);

const readBody = async (req: IncomingMessage): Promise<string> => {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of req) {
    size += (chunk as Buffer).length;
    if (size > MAX_BODY_BYTES) throw new ProblemError(413, "Payload Too Large");
    chunks.push(chunk as Buffer);
  }
  return Buffer.concat(chunks).toString("utf8");
};

const readJson = async (req: IncomingMessage): Promise<Record<string, unknown>> => {
  const text = await readBody(req);
  if (!text) return {};
  try {
    const value: unknown = JSON.parse(text);
    if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error("not an object");
    return value as Record<string, unknown>;
  } catch {
    throw badRequest("Body must be a JSON object");
  }
};

const readCookie = (req: IncomingMessage, name: string): string | undefined =>
  req.headers.cookie
    ?.split(";")
    .map((part) => part.trim().split("="))
    .find(([key]) => key === name)?.[1];

const send = (res: ServerResponse, status: number, body: unknown, contentType = "application/json"): void => {
  res.statusCode = status;
  res.setHeader("content-type", contentType);
  res.end(typeof body === "string" ? body : JSON.stringify(body));
};

const sendProblem = (res: ServerResponse, error: ProblemError): void =>
  send(res, error.status, error.toProblem(), "application/problem+json");

const redirect = (res: ServerResponse, location: string): void => {
  res.statusCode = 303;
  res.setHeader("location", location);
  res.end();
};

const page = (title: string, body: string): string => `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${escapeHtml(title)}</title>
<style>
body{font-family:system-ui,sans-serif;background:#f4f1ec;color:#1d1d1b;display:grid;place-items:center;min-height:100vh;margin:0}
main{background:#fff;padding:2rem;border-radius:12px;max-width:26rem;width:100%;box-shadow:0 2px 12px #0001}
h1{font-size:1.25rem;margin-top:0}.note{font-size:.85rem;color:#555}
button{display:block;width:100%;padding:.75rem;margin:.5rem 0;border-radius:8px;border:1px solid #1d1d1b;background:#fff;font:inherit;cursor:pointer;text-align:left}
button.primary{background:#1d1d1b;color:#fff}button:focus-visible{outline:3px solid #c2410c;outline-offset:2px}
small{display:block;color:#555}
</style></head><body><main>${body}</main></body></html>`;

const signInPage = (users: readonly { sub: string; name: string; email: string; roles: readonly string[] }[], params: URLSearchParams): string => {
  const hidden = [...params]
    .map(([key, value]) => `<input type="hidden" name="${escapeHtml(key)}" value="${escapeHtml(value)}">`)
    .join("");
  const buttons = users
    .map(
      (user) =>
        `<button name="sub" value="${escapeHtml(user.sub)}">${escapeHtml(user.name)}<small>${escapeHtml(user.email)} · ${escapeHtml(user.roles.join(", "))}</small></button>`,
    )
    .join("");
  return page(
    "Sign in (local test IdP)",
    `<h1>Sign in</h1><p class="note">Local test identity provider. Pick a test user.</p>
<form method="post" action="authorize">${hidden}${buttons}</form>`,
  );
};

const productImage = (slug: string): string => {
  let hash = 0;
  for (const char of slug) hash = (hash * 31 + char.charCodeAt(0)) % 360;
  const label = escapeHtml(slug.replace(/-/g, " "));
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 600 450" role="img" aria-label="${label}">
<rect width="600" height="450" fill="hsl(${hash} 35% 85%)"/>
<circle cx="300" cy="200" r="110" fill="hsl(${hash} 40% 60%)"/>
<text x="300" y="390" font-family="system-ui,sans-serif" font-size="30" text-anchor="middle" fill="hsl(${hash} 40% 20%)">${label}</text>
</svg>`;
};

const trimmed = (value: unknown): string => (typeof value === "string" ? value.trim() : "");

const parseImages = (value: unknown): ProductImage[] =>
  (Array.isArray(value) ? value : []).flatMap((entry: Record<string, unknown> | null) => {
    if (!entry || !trimmed(entry.url)) return [];
    const credit = entry.credit as Record<string, unknown> | null | undefined;
    const parsedCredit: ImageCredit | undefined =
      credit && trimmed(credit.creator)
        ? { creator: trimmed(credit.creator), license: trimmed(credit.license), licenseUrl: trimmed(credit.licenseUrl), sourceUrl: trimmed(credit.sourceUrl) }
        : undefined;
    return [{ url: trimmed(entry.url), alt: trimmed(entry.alt), ...(parsedCredit ? { credit: parsedCredit } : {}) }];
  });

const parseProductInput = (value: unknown): ProductInput => {
  const input = (value ?? {}) as Record<string, unknown>;
  const text = (key: string): string => {
    if (typeof input[key] !== "string") throw badRequest(`${key} is required`);
    return (input[key] as string).trim();
  };
  const list = <T>(key: string): T[] => (Array.isArray(input[key]) ? (input[key] as T[]) : []);
  return {
    slug: text("slug"),
    sku: text("sku"),
    name: text("name"),
    description: text("description"),
    priceAmount: Number(input.priceAmount),
    currency: text("currency"),
    categorySlugs: list<string>("categorySlugs").filter((slug) => typeof slug === "string"),
    images: parseImages(input.images),
    attributes: list<{ name: string; value: string }>("attributes"),
  };
};

export const createMockApi = (options: MockApiOptions) => {
  const issuer = `${options.publicUrl}/oidc`;
  const oidc = createOidc(issuer);
  const store = createStore({ publicUrl: options.publicUrl });
  const imageCacheDir = options.imageCacheDir ?? DEFAULT_IMAGE_CACHE;
  const fetchImage = options.fetchImage ?? downloadImage;

  /** Serves a product photo, downloading it on first use; falls back to the drawn placeholder. */
  const sendPhoto = async (res: ServerResponse, slug: string): Promise<void> => {
    const file = join(imageCacheDir, `${slug}.img`);
    let bytes: Buffer | null = await readFile(file).catch(() => null);
    const source = store.photoSourceFor(slug);
    if (!bytes && source) {
      try {
        const downloaded = await fetchImage(source);
        await mkdir(imageCacheDir, { recursive: true });
        await writeFile(file, downloaded);
        bytes = downloaded;
      } catch {
        bytes = null; // offline or the source is gone: show the placeholder instead
      }
    }
    res.setHeader("cache-control", "public, max-age=86400");
    if (!bytes) return send(res, 200, productImage(slug), "image/svg+xml");
    res.statusCode = 200;
    res.setHeader("content-type", imageType(bytes));
    res.end(bytes);
  };

  const authenticate = (req: IncomingMessage): TokenClaims => {
    const header = req.headers.authorization ?? "";
    if (!header.startsWith("Bearer ")) throw new ProblemError(401, "Unauthorized", "Bearer token required");
    const token = header.slice("Bearer ".length);
    const external = options.externalIssuer;
    return external && peekIssuer(token) === external.issuer ? external.verify(token) : oidc.verify(token);
  };

  const requireRole = (claims: TokenClaims, ...roles: Role[]): void => {
    if (!roles.some((role) => claims.roles.includes(role))) {
      throw new ProblemError(403, "Forbidden", `Requires one of the roles: ${roles.join(", ")}`);
    }
  };

  const customer = (req: IncomingMessage): TokenClaims => {
    const claims = authenticate(req);
    requireRole(claims, "customer");
    return claims;
  };

  const graphql = async (req: IncomingMessage) => {
    const claims = authenticate(req); // any valid token may read the catalog
    const body = await readJson(req);
    const variables = (body.variables ?? {}) as Record<string, unknown>;
    // A stub: dispatches on operationName instead of parsing the query.
    switch (body.operationName) {
      // ProductSummaries selects fewer fields; a stub returns them all and the client keeps what it needs.
      case "Products":
      case "ProductSummaries":
        return { products: store.listProducts(variables.categorySlug as string | undefined, Number(variables.first ?? 50)) };
      case "Product":
        return { product: store.getProductBySlug(String(variables.slug ?? "")) };
      case "ProductsByIds":
      case "ProductForEdit":
        return { productsByIds: store.productsByIds((variables.ids as string[] | undefined) ?? []) };
      case "Categories":
        return { categories: store.listCategories() };
      case "CreateProduct":
        requireRole(claims, "admin");
        return { createProduct: store.createProduct(parseProductInput(variables.input)) };
      case "UpdateProduct":
        requireRole(claims, "admin");
        return { updateProduct: store.updateProduct(String(variables.id ?? ""), parseProductInput(variables.input), variables.expectedVersion) };
      default:
        throw badRequest(`Unknown operation ${String(body.operationName)}`);
    }
  };

  const applyCors = (req: IncomingMessage, res: ServerResponse): void => {
    const origin = req.headers.origin;
    if (origin && options.allowedOrigins.includes(origin)) {
      res.setHeader("access-control-allow-origin", origin);
      res.setHeader("vary", "Origin");
      res.setHeader("access-control-allow-headers", "authorization, content-type, idempotency-key");
      res.setHeader("access-control-allow-methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS");
    }
  };

  const handle = async (req: IncomingMessage, res: ServerResponse): Promise<void> => {
    applyCors(req, res);
    const method = req.method ?? "GET";
    if (method === "OPTIONS") {
      res.statusCode = 204;
      res.end();
      return;
    }
    const url = new URL(req.url ?? "/", options.publicUrl);
    const path = url.pathname;
    let match: RegExpMatchArray | null;

    if (path === "/health") return send(res, 200, { status: "UP" });

    if ((match = path.match(/^\/images\/([a-z0-9-]+)\.jpg$/))) return sendPhoto(res, match[1]!);

    if ((match = path.match(/^\/images\/([a-z0-9-]+)\.svg$/))) {
      res.setHeader("cache-control", "public, max-age=3600");
      return send(res, 200, productImage(match[1]!), "image/svg+xml");
    }

    // ---- OIDC provider ----
    if (path === "/oidc/.well-known/openid-configuration") return send(res, 200, oidc.discovery());
    if (path === "/oidc/jwks") return send(res, 200, { keys: [] });
    if (path === "/oidc/authorize" && method === "GET") {
      const user = oidc.ssoUser(readCookie(req, SSO_COOKIE));
      if (user) return redirect(res, oidc.issueCode(user, url.searchParams));
      return send(res, 200, signInPage(oidc.users(), url.searchParams), "text/html; charset=utf-8");
    }
    if (path === "/oidc/authorize" && method === "POST") {
      const form = new URLSearchParams(await readBody(req));
      const { sessionId, user } = oidc.startSso(form.get("sub") ?? "");
      form.delete("sub");
      res.setHeader("set-cookie", `${SSO_COOKIE}=${sessionId}; Path=/oidc; HttpOnly; SameSite=Lax`);
      return redirect(res, oidc.issueCode(user, form));
    }
    if (path === "/oidc/token" && method === "POST") {
      const form = new URLSearchParams(await readBody(req));
      const basic = req.headers.authorization?.startsWith("Basic ")
        ? Buffer.from(req.headers.authorization.slice(6), "base64").toString().split(":")
        : undefined;
      try {
        const tokens = oidc.token(
          form,
          basic ? { clientId: decodeURIComponent(basic[0] ?? ""), clientSecret: decodeURIComponent(basic[1] ?? "") } : undefined,
        );
        res.setHeader("cache-control", "no-store");
        return send(res, 200, tokens);
      } catch (error) {
        if (error instanceof ProblemError) {
          return send(res, error.status, { error: error.title, error_description: error.detail });
        }
        throw error;
      }
    }
    if (path === "/oidc/userinfo") {
      const claims = authenticate(req);
      return send(res, 200, { sub: claims.sub, email: claims.email, name: claims.name, roles: claims.roles });
    }
    if (path === "/oidc/logout") {
      oidc.endSso(readCookie(req, SSO_COOKIE));
      res.setHeader("set-cookie", `${SSO_COOKIE}=; Path=/oidc; HttpOnly; SameSite=Lax; Max-Age=0`);
      const target = url.searchParams.get("post_logout_redirect_uri");
      if (target && isLocalUrl(target)) return redirect(res, target);
      return send(res, 200, page("Signed out", "<h1>Signed out</h1>"), "text/html; charset=utf-8");
    }

    // ---- Klarna test-mode hosted payment page ----
    if (path === "/klarna-test/pay") {
      const params = method === "POST" ? new URLSearchParams(await readBody(req)) : url.searchParams;
      const order = store.getOrder(params.get("orderId") ?? "");
      const returnUrl = params.get("returnUrl") ?? "";
      if (!isLocalUrl(returnUrl)) throw badRequest("returnUrl must be a localhost URL");
      if (method === "POST") {
        store.completePayment(order.id, params.get("decision") === "approve");
        const back = new URL(returnUrl);
        back.searchParams.set("orderId", order.id);
        return redirect(res, back.toString());
      }
      const hidden = `<input type="hidden" name="orderId" value="${escapeHtml(order.id)}"><input type="hidden" name="returnUrl" value="${escapeHtml(returnUrl)}">`;
      return send(
        res,
        200,
        page(
          "Klarna (test mode)",
          `<h1>Pay ${escapeHtml(formatMoney(order.total))}</h1>
<p class="note">Klarna test mode, order ${escapeHtml(order.number)}. No real money moves.</p>
<form method="post">${hidden}
<button class="primary" name="decision" value="approve">Approve with test card</button>
<button name="decision" value="decline">Decline (simulate a failed payment)</button></form>`,
        ),
        "text/html; charset=utf-8",
      );
    }

    // ---- catalog-service ----
    if (path === "/catalog/graphql" && method === "POST") {
      try {
        return send(res, 200, { data: await graphql(req) });
      } catch (error) {
        if (error instanceof ProblemError && error.status !== 401 && error.status !== 403) {
          return send(res, 200, { errors: [{ message: error.detail ?? error.title, extensions: { status: error.status } }] });
        }
        throw error;
      }
    }

    // ---- order-service ----
    if (path === "/v1/cart" && method === "GET") return send(res, 200, store.getCart(customer(req).sub));
    if (path === "/v1/cart/items" && method === "POST") {
      const claims = customer(req);
      const body = await readJson(req);
      return send(res, 200, store.addToCart(claims.sub, body.productId, body.quantity));
    }
    if ((match = path.match(/^\/v1\/cart\/items\/([\w-]+)$/))) {
      const claims = customer(req);
      if (method === "PATCH") return send(res, 200, store.setCartQuantity(claims.sub, match[1]!, (await readJson(req)).quantity));
      if (method === "DELETE") return send(res, 200, store.removeCartLine(claims.sub, match[1]!));
    }
    if (path === "/v1/checkout" && method === "POST") {
      const claims = customer(req);
      const key = req.headers["idempotency-key"];
      if (typeof key !== "string" || key.length < 8) throw badRequest("Idempotency-Key header is required");
      const body = await readJson(req);
      const returnUrl = String(body.returnUrl ?? "");
      if (!isLocalUrl(returnUrl)) throw badRequest("returnUrl must be a localhost URL");
      const result = store.checkout({ sub: claims.sub, email: claims.email ?? "" }, key, body.shippingAddress, returnUrl);
      return send(res, 201, result);
    }
    if (path === "/v1/orders" && method === "GET") return send(res, 200, store.listOrdersFor(customer(req).sub));
    if ((match = path.match(/^\/v1\/orders\/([\w-]+)$/)) && method === "GET") {
      return send(res, 200, store.getOrderFor(customer(req).sub, match[1]!));
    }
    if (path === "/v1/admin/orders" && method === "GET") {
      requireRole(authenticate(req), "admin");
      const status = url.searchParams.get("status") ?? undefined;
      if (status && !ORDER_STATUSES.includes(status as OrderStatus)) throw badRequest(`Unknown status ${status}`);
      return send(
        res,
        200,
        store.listAllOrders({
          status: status as OrderStatus | undefined,
          from: url.searchParams.get("from") ?? undefined,
          to: url.searchParams.get("to") ?? undefined,
        }),
      );
    }
    if ((match = path.match(/^\/v1\/admin\/orders\/([\w-]+)$/)) && method === "GET") {
      requireRole(authenticate(req), "admin");
      return send(res, 200, store.getOrder(match[1]!));
    }

    // ---- payment-service ----
    if ((match = path.match(/^\/v1\/payments\/([\w-]+)$/)) && method === "GET") {
      return send(res, 200, store.getPaymentFor(customer(req).sub, match[1]!));
    }

    // ---- inventory-service (admin API) ----
    if ((match = path.match(/^\/v1\/admin\/stock\/([\w-]+)$/)) && method === "GET") {
      requireRole(authenticate(req), "admin");
      return send(res, 200, store.getStock(match[1]!));
    }
    if ((match = path.match(/^\/v1\/admin\/stock\/([\w-]+)$/)) && method === "PUT") {
      requireRole(authenticate(req), "admin");
      const body = await readJson(req);
      return send(res, 200, store.setStock(match[1]!, body.onHand, body.expectedOnHand));
    }

    // ---- fulfillment-service ----
    if (path === "/v1/pick-jobs" && method === "GET") {
      requireRole(authenticate(req), "warehouse", "admin");
      return send(res, 200, store.listPickJobs());
    }
    if ((match = path.match(/^\/v1\/pick-jobs\/([\w-]+)\/release$/)) && method === "POST") {
      const claims = authenticate(req);
      requireRole(claims, "warehouse", "admin");
      return send(res, 200, store.releasePickJob(match[1]!, claims.sub, claims.roles.includes("admin")));
    }
    if ((match = path.match(/^\/v1\/pick-jobs\/([\w-]+)\/(claim|packed)$/)) && method === "POST") {
      const claims = authenticate(req);
      requireRole(claims, "warehouse");
      const job = match[2] === "claim" ? store.claimPickJob(match[1]!, claims.sub) : store.markPacked(match[1]!, claims.sub);
      return send(res, 200, job);
    }

    throw notFound(`Route ${method} ${path}`);
  };

  const server: Server = createServer((req, res) => {
    handle(req, res).catch((error: unknown) => {
      if (error instanceof ProblemError) return sendProblem(res, error);
      console.error("Unhandled mock-api error", error instanceof Error ? error.message : error);
      sendProblem(res, new ProblemError(500, "Internal Server Error"));
    });
  });

  return { server, store, oidc };
};
