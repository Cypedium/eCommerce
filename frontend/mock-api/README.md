# mock-api (local development only)

A single Node process that stands in for everything the frontends talk to, so they run without the Java services. To run them against the real services instead, see the root README, "Frontends against the Java services":

- **APIM + services:** the REST and GraphQL contracts in `libs/contracts`, backed by in-memory data. It follows the real saga: stock is reserved at checkout, the payment page comes from `GET /v1/payments/{orderId}` (not from checkout, as with payment-service), the payment outcome comes from the Klarna test page, a pick job is created on capture, and packing triggers a PostNord-style label and "Shipped" about 3 s later. Orders left unpaid for 15 minutes are cancelled and their stock released.
- **Identity provider:** OIDC discovery, Authorization Code + PKCE, refresh tokens and client credentials, with a page to pick a test user. Tokens are HS256 JWTs signed with a key generated at start-up, so they stop working when the process restarts.
- **Klarna test page:** `/klarna-test/pay`, with Approve and Decline.

## Catalog and photos

The mock catalog has 130 products: 60 kitchen, 30 outdoor and 40 home. Each product type in [`src/catalog-data.ts`](src/catalog-data.ts) is expanded into size or colour variants by [`src/seed.ts`](src/seed.ts). Five hand-written products keep fixed IDs and stock for the tests; for example, `enamel-mug` has 1 unit, for the last-unit race.

Half of the catalog (65 products) is on sale at 5, 10, 15, 20 or 25% off. Which products and how much are picked from a hash of the slug, so every run and every test sees the same sale. `price` is the sale price, rounded to whole kronor, and is what carts and orders charge. `compareAtPrice` is the list price, and is `null` when a product is not on sale. Admins edit the list price; the discount stays.

Every product has a real, openly licensed photo (CC BY, CC0 or public domain) found through [Openverse](https://openverse.org):

- [`src/data/image-picks.json`](src/data/image-picks.json) lists the chosen photos. Each was checked by eye to show the product, with no people in focus.
- [`src/data/product-images.json`](src/data/product-images.json) holds each photo's creator, license and source. The storefront shows this credit under the photo and on `/photo-credits`, as CC BY requires.
- `GET /images/{slug}.jpg` downloads the photo once and keeps it in `.cache/images/` (about 6 MB, not in Git). Without internet it serves the drawn placeholder instead.

To change the photos:

```bash
node scripts/build-image-manifest.ts search   # cache candidates per product type in .cache/openverse/
# look at the candidates, then edit src/data/image-picks.json
node scripts/build-image-manifest.ts build    # rewrite src/data/product-images.json
```

## Roles

It checks roles like the real services do (401 with no token, 403 for the wrong role, customers see only their own orders). It is not a substitute for contract tests against the real services, and it is never deployed.

```bash
pnpm dev:mock-api          # from the repo root; http://localhost:4000
```

| Variable | Default |
| --- | --- |
| `MOCK_API_PORT` | `4000` |
| `MOCK_API_PUBLIC_URL` | `http://localhost:4000` |
| `MOCK_API_ALLOWED_ORIGINS` | `http://localhost:3000,http://localhost:5174` |

The GraphQL endpoint dispatches on `operationName` and does not parse queries. Use the operation names the apps send.
