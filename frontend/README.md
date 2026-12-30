# Frontend

pnpm workspace for the two MVP web apps, plus what they share.

| Package | What it is | Port |
| --- | --- | --- |
| [`storefront-web`](storefront-web/README.md) | Nuxt 4 SSR shop. Its Nitro server is the BFF: it holds the tokens and calls APIM | 3000 |
| [`admin-web`](admin-web/README.md) | Vue 3 SPA for admins (orders, products, stock) and warehouse staff (pick queue), role-based routes | 5174 |
| [`packages/shared`](packages/shared) | Domain types, order status labels, money and date formatting, polling (`startPolling`), the catalog GraphQL client (queries, mutations, error handling; each app passes its own transport) and the request types and validation rules (`validation.ts`) shared by the storefront, its BFF and the mock API | n/a |
| [`mock-api`](mock-api/README.md) | Local stand-in for APIM, the Java services and the identity provider. Dev only, never deployed | 4000 |

## Run it locally (no backend needed)

Needs Node 22.22.3+, 24.15+ or 26 (Nuxt 4.7 requires it) and pnpm 12 (`corepack enable` or `npx pnpm@12`).

```bash
pnpm install                                  # from the repo root
cp frontend/storefront-web/.env.example frontend/storefront-web/.env
# fill in NUXT_SESSION_PASSWORD (32+ random chars) and NUXT_OIDC_CLIENT_SECRET (any value for the mock)

pnpm dev:mock-api                             # terminal 1: http://localhost:4000
pnpm --filter storefront-web dev              # terminal 2: http://localhost:3000
pnpm --filter admin-web dev                   # terminal 3: http://localhost:5174
```

Sign in with one of the mock test users:

| User | Role | Use it for |
| --- | --- | --- |
| Anna Andersson, Bertil Berg | `customer` | Shopping in the storefront |
| Ada Admin | `admin` | Orders dashboard, products and stock |
| Wilma Warehouse | `warehouse` | Pick queue |

The mock sign-in page keeps you signed in (like a real identity provider session). Use "Sign out" to switch users.

### Walk the MVP flow

1. Storefront: add a product to the cart, sign in as Anna, check out.
2. On the Klarna test page choose **Approve**. The order page shows "Paid".
3. Admin app as Wilma: **Claim oldest order**, tick the items, **Mark packed**.
4. About 3 s later the order is "Shipped" with a PostNord tracking number, in the storefront and the admin order view.

Choose **Decline** instead to see "Payment failed" and the stock released. The *Enamel camp mug* has one unit, for trying the last-unit race with Anna and Bertil.

The catalog has 130 products with real photos (see [mock-api](mock-api/README.md#catalog-and-photos)). The mock downloads each photo the first time it is shown, so the first page load needs internet and takes a few seconds.

## Scripts (from the repo root)

| Command | What it does |
| --- | --- |
| `pnpm test` | Vitest in every package |
| `pnpm test:coverage` | Vitest with line coverage; fails below 70%. HTML report in each package's `coverage/` |
| `pnpm lint` | Type-checks every package with TypeScript 7 |
| `pnpm build` | Builds both apps |

`lint` is a type check for now. ESLint (`typescript-eslint`) and `vue-tsc` do not support TypeScript 7 yet. See [ADR 0001](../docs/adr/0001-mvp-frontend.md).

## Against the real stack

Locally, the nginx gateway in `docker-compose.yml` stands in for APIM on `http://localhost:8000`: see the root README, "Frontends against the Java services".

Point the apps at APIM (or the local gateway) and the identity provider instead of the mock:

- storefront: `NUXT_API_BASE_URL`, `NUXT_CATALOG_GRAPHQL_URL`, `NUXT_OIDC_ISSUER`, `NUXT_OIDC_CLIENT_ID`, `NUXT_OIDC_CLIENT_SECRET`, and `NUXT_OIDC_SCOPE=openid profile email` with Keycloak (see the [storefront README](storefront-web/README.md))
- admin: the values in `/config.json` (written by the container at start-up), including `storefrontUrl` so warehouse staff return to the storefront when they sign out

Staff who sign in on the storefront are sent straight to the admin app (`NUXT_ADMIN_WEB_URL`), admins to the orders and warehouse staff to the pick queue; the shop keeps no session for them.

The API shapes come from [`libs/contracts`](../libs/contracts).
