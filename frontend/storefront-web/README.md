# storefront-web

The shopper UI: Nuxt 4 with server-side rendering. Its Nitro server is a backend-for-frontend (BFF):

- It runs the OIDC Authorization Code + PKCE flow as a confidential client and keeps the tokens server-side.
- The browser gets only an HttpOnly, sealed `shop_session` cookie holding a random session key. Tokens and the guest cart live in Nitro storage: memory locally, Redis in the cluster (configure the `sessions` mount).
- The browser never calls APIM. It calls the BFF routes below, and the BFF calls APIM with the shopper's token. Catalog reads always use the BFF's own client-credentials token (`catalog.read`), signed in or not, because the catalog is the same for everyone.

## Performance

Why it is built this way: [ADR 0008](../../docs/adr/0008-storefront-bff-performance-and-validation.md).

- **Photos load in order of need.** The first row of cards (4) loads at once, the first card with `fetchpriority="high"`; the rest are lazy and decode off the main thread. The product page fetches its photo first. Pages add `<link rel="preconnect">` to the photo host, taken from the product data, so no host is baked into the build. Photos are not resized here: the image host serves them 600 px wide (about 43 KB each). Resizing belongs at the image host or a CDN; `@nuxt/image` was left out because it bakes its allowed hosts into the build and resizes on the storefront pod.
- **Product summaries for lists.** Home, category and favorites pages fetch `ProductSummary` items: about half the data of whole products. With the 130 mock products the home page payload drops from 94 KB to 51 KB (21 to 11 KB gzipped), and the favorites page from 97 KB to 54 KB.
- **Catalog cache.** The three catalog routes share an in-memory cache per pod: an answer is fresh for 30 s, then served stale for up to 5 min while it reloads in the background. Concurrent misses share one GraphQL call. Failures and unknown products are never cached, and at most 500 queries are kept. The guest cart is priced uncached, so it always shows current prices and stock; checkout checks stock again in order-service.
- **One token request at a time.** Parallel requests from one browser share one token refresh, so a rotated refresh token is never used twice. A request that loaded the session before another one refreshed it picks up the stored tokens. Parallel catalog reads share one client-credentials request, and a rejected BFF token is renewed and the call retried once, without signing the shopper out.
- **Per request**, the signed-in check runs once, however many times a handler asks.
- **In the browser**, the layout loads session and cart in parallel. The cart and session stores share a load in progress (the layout and the cart page ask at the same time), and the cart keeps only the newest answer, so quick quantity changes cannot be overwritten by a slow older response.
- **Search** builds the lower-cased, accent-free text of every product once per product list (`createSearchIndex`), so a keystroke only compares strings. The filter runs 150 ms after typing pauses; clearing the box shows every product at once.

## Pages

| Route | Rendering | Notes |
| --- | --- | --- |
| `/` | SSR, cached 60 s (SWR) in production | All products. Title, meta description, canonical, `ItemList` JSON-LD. Search box filters the loaded products by name, description or article number |
| `/categories/:slug` | SSR, cached 60 s in production | Products in one category, with the same search box |
| `/products/:slug` | SSR, cached 60 s in production | `Product` + `Offer` JSON-LD, add to cart, photo credit |
| `/cart` | Client | Guest or shopper cart |
| `/checkout` | Client, signed in | Shipping address, then redirect to the Klarna (test mode) payment page |
| `/checkout/complete` | Client, signed in | Klarna return URL, forwards to the order page |
| `/favorites` | SSR shell, list client-side, `noindex` | Products saved with the heart on a product card |
| `/photo-credits` | SSR, cached 1 h in production | Creator and license of every product photo |
| `/orders`, `/orders/:id` | SSR, signed in | Status, progress timeline, history, tracking. Polls every 3 s until the order is shipped or failed, paused while the tab is hidden |

Per-user parts of the layout (account menu, cart count) render only in the browser, so cached catalog HTML never contains anyone's data.

- **Header**: icons for account (sign in, or "My orders" when signed in), favorites and cart, each with a text label for screen readers. Favorites and cart show a count badge.
- **Favorites**: the heart on each product card toggles a favorite. IDs are kept in `localStorage` (`Aurell-goods:favorites`), in this browser only; there is no favorites API yet.
- **Sale prices**: when the catalog returns `compareAtPrice`, cards and the product page show a `-N%` badge (cards) and the sale price before the struck-through old price. `price` is always what the shopper pays, so cart and checkout need no changes.

## BFF API

| Method and path | Auth | Calls |
| --- | --- | --- |
| `GET /api/session` | none | Who is signed in |
| `GET /api/catalog/products?category=&view=` | none (service token, cached) | catalog GraphQL `products`. Answers `ProductSummary[]` (card fields, first image, no credits or attributes); `view=full` answers whole products (photo-credits page) |
| `GET /api/catalog/products/:slug` | none (service token, cached) | catalog GraphQL `product` |
| `GET /api/catalog/categories` | none (service token, cached) | catalog GraphQL `categories` |
| `GET /api/cart` | guest or customer | guest cart priced from catalog, or `GET /v1/cart` |
| `POST /api/cart/items` | guest or customer | guest cart, or `POST /v1/cart/items` |
| `PATCH`, `DELETE /api/cart/items/:productId` | guest or customer | guest cart, or `/v1/cart/items/{id}` |
| `POST /api/checkout` | customer | `POST /v1/checkout` with `Idempotency-Key`, then `GET /v1/payments/{orderId}` until the payment page is ready (see below) |
| `GET /api/orders`, `GET /api/orders/:id` | customer | `/v1/orders` (the service enforces ownership) |
| `GET /auth/login?returnTo=` | none | Starts sign-in (`returnTo` must be a relative path) |
| `GET /auth/callback` | none | Code exchange, ID token checks, new session key, guest-cart merge. Staff are sent on to admin-web (admins to `/orders`, warehouse staff to `/warehouse`), and the shop keeps no session for them |
| `POST /auth/logout` | none | Ends the session and the identity provider session |

**Payment page after checkout.** order-service places the order, and payment-service prepares the Klarna page once it has consumed `order.placed` (ADR 0005), so checkout's answer has no `nextAction`. The BFF then reads `GET /v1/payments/{orderId}` every 300 ms for up to 10 s and returns the page as `nextAction`, so the checkout page still gets one answer and redirects. 404 and `PENDING` mean "not yet". A payment that is already authorized, captured or failed ends the wait without a page, and the shopper goes to the order page. After 10 s the BFF answers 503 "the payment page is not ready yet"; the order is placed, and **Continue to payment** again sends the same `Idempotency-Key`, which returns the same order and waits again ([ADR 0010](../../docs/adr/0010-local-api-gateway.md)).

`POST`, `PATCH` and `DELETE` requests must carry an `Origin` header matching `NUXT_PUBLIC_SITE_URL` (CSRF protection on top of `SameSite=Lax`). Errors from the services pass through as RFC 7807 problem details.

Request bodies are checked in the BFF with the parsers in `@shop/shared` (`validation.ts`) before any service is called: a quantity must be a whole number from 1 to 99, and the shipping address follows order-service's rules (Swedish postal code, `SE` only, field lengths, email and phone format). A body that breaks a rule gets `400` with a problem detail naming the field, for example `shippingAddress.postalCode: Enter a postal code like 111 22.` The checkout page runs the same rules on submit, shows the message under each field and sends nothing until the address is valid. The browser and the BFF share the request types (`AddCartItemRequest`, `SetCartQuantityRequest`, `CheckoutRequest`).

## Environment variables

| Variable | Default | Notes |
| --- | --- | --- |
| `NUXT_PUBLIC_SITE_URL` | `http://localhost:3000` | Public origin. Used for canonical URLs, redirects and the Origin check |
| `NUXT_API_BASE_URL` | `http://localhost:4000` | APIM base URL (REST under `/v1`) |
| `NUXT_CATALOG_GRAPHQL_URL` | `http://localhost:4000/catalog/graphql` | Catalog GraphQL endpoint behind APIM |
| `NUXT_OIDC_ISSUER` | `http://localhost:4000/oidc` | Keycloak realm, Entra External ID tenant or the mock |
| `NUXT_OIDC_CLIENT_ID` | `storefront-web` | |
| `NUXT_OIDC_CLIENT_SECRET` | none | Secret. `.env` locally, Key Vault in Azure |
| `NUXT_OIDC_SCOPE` | `openid profile email offline_access` | `offline_access` gets Entra to issue refresh tokens. With local Keycloak use `openid profile email`: there `offline_access` makes the sign-in an offline-only session, which ends single sign-on to admin-web and makes sign-out fail with `session_expired` |
| `NUXT_SESSION_PASSWORD` | none | Secret, at least 32 characters. Seals the session cookie |
| `NUXT_SESSION_COOKIE_SECURE` | `true` | Set `false` only for plain-http localhost |
| `NUXT_ADMIN_WEB_URL` | `http://localhost:5174` | admin-web origin. After signing in here, admins land on its `/orders` and warehouse staff on its `/warehouse` pick queue |

## Commands

```bash
pnpm --filter storefront-web dev      # dev server on :3000
pnpm --filter storefront-web build    # production build in .output/
pnpm --filter storefront-web test     # Vitest: OIDC, PKCE, redirects, guest cart, backend client, SEO helpers
pnpm --filter storefront-web lint     # TypeScript 7 check of server and app .ts files
```
