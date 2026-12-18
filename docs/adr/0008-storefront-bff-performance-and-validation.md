# ADR 0008: Storefront BFF caching, request validation and photos

- Status: Accepted
- Date: 2026-12-18

## Context

The storefront's Nitro server is the BFF: every browser request goes through it (CLAUDE.md §7). Before this change it had four problems:

- **Catalog reads.** Every page view and every guest-cart render called catalog GraphQL with the shopper's token. Answers that are the same for every visitor were fetched again for each one.
- **List pages.** Home, category and favorites pages loaded whole products (all images, attributes, categories) to draw a card.
- **Request bodies.** Each route checked its body in its own way. Bad input reached order-service and came back as a generic error, and the checkout form only found out after a round trip.
- **Photos.** Every product photo on a list page was lazy, including the first row on screen, which delayed the largest paint.

The catalog targets are p95 < 300 ms for GraphQL (CLAUDE.md §10) and Lighthouse SEO ≥ 90 for catalog pages (§8).

## Decisions

1. **An in-memory catalog cache in each BFF pod.**
   - Catalog reads always use the BFF's own `catalog.read` client-credentials token, never the shopper's. The answer is then the same for everyone and can be shared.
   - An answer is fresh for 30 s, then served stale for up to 5 min while one background call reloads it. Concurrent misses share one call. At most 500 queries are kept.
   - Failures and unknown products are never cached.
   - The guest cart is priced without the cache, and order-service prices and reserves stock again at checkout, so a stale price is never charged.
2. **List pages load product summaries.**
   - The `ProductSummaries` operation returns what a card and the search box need: name, description, article number, one image, price, compare-at price and stock.
   - `/api/catalog/products` answers summaries by default, and whole products only with `?view=full` (the photo-credits page).
3. **One set of request rules in `@shop/shared`.**
   - `validation.ts` holds the request types (`AddCartItemRequest`, `SetCartQuantityRequest`, `CheckoutRequest`) and their parsers. The shipping address rules mirror order-service's Bean Validation on `CheckoutRequest.Address`.
   - The BFF parses each body before calling a service. A broken rule gives `400` with an RFC 7807 problem detail that names the field and never repeats the input.
   - The checkout page runs the same rules on submit and shows the message under each field. The mock API uses them too.
   - The services keep their own validation. They are the source of truth; the shared rules only catch mistakes earlier.
4. **Explicit response types on `$fetch`.** Nuxt generates types for the BFF routes, but in the app they resolve to `any`. The pages keep naming the response type, and request bodies are checked with `satisfies` against the shared request types.
5. **Photos: loading hints, no resizing in the storefront.**
   - The first row of cards (4) loads at once, the first card with `fetchpriority="high"`; the rest are lazy. The product page fetches its photo first.
   - Pages preconnect to the photo host, taken from the product data at runtime.
   - Photos are served at 600 px (about 43 KB). Resizing, if needed, belongs at the image host or a CDN.

Rejected:

- **Redis as a shared catalog cache.** One more network hop and a new dependency for the storefront, for data that is public and changes rarely. Each pod warming its own cache is cheap.
- **No cache, only the 60 s rendered-page cache.** The BFF's catalog API and cache misses on rendered pages would still call GraphQL for every request.
- **h3's `readValidatedBody`.** It replaces the parser's message with "Validation Error", so the shopper would not learn which field is wrong.
- **A schema library (zod, valibot).** A new dependency for four small request bodies.
- **`@nuxt/image` with IPX.** It needs `ipx` and the native `sharp` library. It writes its allowed image hosts into the build, against CLAUDE.md §8 (URLs injected at runtime). It also adds a public `/_ipx/**` route that resizes photos on the storefront pod.

## Consequences

- Most catalog page views and BFF catalog calls are answered from memory. After a price or stock change, a pod may show the old value for up to 30 s, and longer only while the catalog is failing. Checkout is unaffected.
- Each pod keeps its own cache, so two pods can briefly disagree. Scaling out does not reduce catalog load as much as a shared cache would.
- A change to the address rules in order-service must be made in `validation.ts` too. A mismatch is safe in one direction only: if the shared rules are looser, order-service still rejects the request.
- `.vue` files are not type-checked (no vue-tsc), so the `satisfies` checks in pages are enforced by the editor, not by `pnpm lint`.
- If photos ever need several sizes, the image host has to provide them, and the storefront then adds `srcset`.
