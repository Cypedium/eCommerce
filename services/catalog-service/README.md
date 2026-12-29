# catalog-service

Products, categories and prices. The storefront reads product, price and stock in one GraphQL query. Admins create and edit products. Stock levels come from inventory-service events. Built on [platform-starter](../../libs/platform-starter/README.md).

## API

GraphQL at `POST /graphql`. The schema is the contract [libs/contracts/graphql/catalog.graphqls](../../libs/contracts/graphql/catalog.graphqls), served as-is; the build copies it from `libs/contracts`, so there is no second copy to drift.

| Operation | Who | Notes |
| --- | --- | --- |
| `products(categorySlug, first)` | any valid token | Ordered by creation. `first` defaults to 50 and is capped at 200. |
| `productPage(categorySlug, first, after)` | any valid token | The same order, one page at a time: `edges { cursor node }` and `pageInfo { hasNextPage endCursor }`. Pass `endCursor` as `after` for the next page. `first` is 1–200 (default 50). The cursor is opaque and stays valid when products are added ([ADR 0009](../../docs/adr/0009-cursor-paging.md)). |
| `product(slug)` | any valid token | `null` if unknown. |
| `productsByIds(ids)` | any valid token | Requested order, unknown IDs skipped, at most 200 IDs. |
| `categories` | any valid token | Ordered by name. |
| `createProduct(input)` | `admin` | New ID `prod-<n>`. Starts with stock 0 and no sale. |
| `updateProduct(id, input, expectedVersion)` | `admin` | Replaces the editable fields. Keeps the sale discount and stock. `expectedVersion` is optional: the product's `version` when the admin opened it. If someone else has saved since, nothing is saved. |

- **Access:** any valid token may read, whatever its role or scope; only admins may write ([ADR 0012](../../docs/adr/0012-catalog-reads-need-only-a-token.md)).
- **Pricing:**
  - `ProductInput.priceAmount` is the list price.
  - `price` is what the shopper pays: the list price less `discount_percent`, rounded half-up to whole kronor. The rounding matches `applyDiscount` in `frontend/packages/shared`.
  - `compareAtPrice` is the list price when the product is on sale, otherwise `null`.
  - Discounts come from the demo seed for now. Promotions are out of MVP scope.
- **Validation:** slug and SKU formats, price ≥ 0, `SEK` only, 1–10 existing categories, and http(s) URLs only. URLs end up in `src` and `href` attributes in the storefront.
- **Query limit:** a request may cost at most 150: 20 per top-level field and 1 per field below it. That is about three full product reads. More is refused before anything runs, so one request cannot take all database connections. Introspection costs 20.
- **Errors:** GraphQL errors with `extensions.classification`:
  - `BAD_REQUEST` (invalid input, duplicates, a product edited by someone else since `expectedVersion`, an invalid cursor or `first` outside 1–200), with `extensions.violations: [{field, message}]` for input fields and no echoed values. A value that passes validation but that the database cannot store is also `Invalid input`
  - `NOT_FOUND`
  - `FORBIDDEN` (wrong role)
  - `ExecutionAborted` (over the query limit)
  - HTTP 401 without a valid token

## Events

| Direction | Topic | Contract |
| --- | --- | --- |
| Consumes | `inventory.stock-changed` (group `catalog-service`) | [v1 schema](../../libs/contracts/events/inventory.stock-changed.v1.schema.json) |

Each event sets an absolute `stockAvailable`. If it is ever wrong, saving the product's stock in the admin app sends it again.
- **Duplicates** are skipped by `event-id` (platform `IdempotentConsumer`).
- **Late or replayed events** are skipped by `occurred-at`, so stock never moves backwards.
- **Malformed events** are logged without their payload and skipped, so the partition keeps moving.

The service publishes no events (`platform.outbox.enabled: false`).

## Data

PostgreSQL database `catalog` (Flyway, [db/migration](src/main/resources/db/migration)), with tables `product`, `category`, `product_category`, `product_image` and `product_attribute`. The platform tables live in the `platform` schema.

The **`local` profile** also loads the demo catalog: 130 products, 65 on sale, with openly licensed photos and credits. It comes from [db/seed/R__demo_catalog.sql](src/main/resources/db/seed/R__demo_catalog.sql), which `node services/catalog-service/scripts/generate-seed.ts` generates from the mock API's seed. Never enable it outside local development.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `PORT` | `8101` | GraphQL/HTTP port |
| `MANAGEMENT_PORT` | `9101` | Health probes (`/actuator/health/liveness`, `/readiness`) without a token. Cluster-internal only. |
| `DB_HOST`, `POSTGRES_PORT` | `localhost`, `5432` | Database host and port |
| `POSTGRES_SERVICE_PASSWORD` | — | Password of the `catalog` role. Read from the repo's `.env` locally, from Key Vault in Azure. |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `OIDC_ISSUER_URI` | `http://localhost:8080/realms/shop` | Token issuer (Keycloak locally, Entra External ID in Azure) |

Any Spring property can also be set as an environment variable, e.g. `SPRING_DATASOURCE_URL`.

## Run locally

```bash
docker compose up -d --wait                                   # repo root
./mvnw -pl services/catalog-service spring-boot:run -Dspring-boot.run.profiles=local
```

Spring Boot DevTools restarts the service in a few seconds whenever its classes change. Recompile with your IDE's build, or run `./mvnw -pl services/catalog-service compile` in another terminal. DevTools is off in tests and in the packaged jar, and is not included in it. LiveReload is disabled because there is no browser page to reload.

Call it with any token from the `shop` realm, e.g. the storefront's client-credentials token. To point the storefront at it instead of the mock API, set `NUXT_CATALOG_GRAPHQL_URL=http://localhost:8101/graphql` in `frontend/storefront-web/.env` and sign in with Keycloak.

## Tests

`./mvnw verify -pl services/catalog-service` (needs Docker):

- **`PricingTest`:** the rounding rule.
- **`ProductCursorTest`:** the cursor format: round trip, and rejection of text that is not a cursor.
- **`CatalogServiceIT`:** Postgres 19 and Kafka 4.4 via Testcontainers, with the real migrations and seed. Hibernate validates the mapping at startup. It runs every query and mutation over HTTP as customer, admin and service tokens, and walks `productPage` through the whole catalog and one category, also while a product is added. It also sends stock events, including duplicate, stale, malformed, contract-breaking and unknown-product ones.
