# admin-web

One Vue 3 SPA for store admins and warehouse staff, with role-based routes (Vite, Pinia, Vue Router).

## Routes

| Route | Role | What it does |
| --- | --- | --- |
| `/orders` | `admin` | Order dashboard: counts by status, filter by status and date (ADM-1). Refreshes every 10 s |
| `/orders/:id` | `admin` | Status history of every saga step and the failed step, if any |
| `/products`, `/products/new`, `/products/:id` | `admin` | Create and edit products (catalog GraphQL mutations), see stock levels and set stock on hand. A save is refused if someone else changed the product, or the stock changed, since the page showed it. Fields the service refuses are marked in the form. Only the first photo can be edited; saving keeps the others |
| `/warehouse` | `warehouse`, `admin` | Pick queue: workers claim the oldest job, tick off items, and mark it packed or release it. Admins see the queue and can release any claimed job. Large touch targets for tablets |
| `/` | any staff | Sends admins to `/orders`, warehouse staff to `/warehouse` |

The router hides pages a role cannot use. The services still check every role on every call (401/403); the UI is not the security boundary.

## Sign-in

Authorization Code + PKCE with `oidc-client-ts`. Tokens are kept **in memory only** (`InMemoryWebStorage`), never in localStorage or sessionStorage. Reloading the page signs in again, which is instant while the identity provider session is alive. Roles come from the `roles` claim (Entra) or `realm_access.roles` (Keycloak).

## Runtime configuration

The app reads `/config.json` at start-up, so one build runs in every environment:

```json
{
  "apiBaseUrl": "https://<apim>",
  "catalogGraphqlUrl": "https://<apim>/catalog/graphql",
  "oidcAuthority": "https://<issuer>",
  "oidcClientId": "admin-web",
  "storefrontUrl": "https://<storefront>"
}
```

`storefrontUrl` is optional. Warehouse staff sign in on the storefront, which sends them on to `/warehouse` here; when they sign out, the identity provider sends them back to the storefront. Admins, and everyone when `storefrontUrl` is not set, return to this app. The identity provider must allow that address as a post-logout redirect for the `admin-web` client.

`public/config.json` points at the local mock-api, including its built-in sign-in.

To sign in with local Keycloak instead, copy `config.local.example.json` to `config.local.json`. That file is git-ignored. When it exists, `pnpm dev` and `pnpm preview` serve it as `/config.json`. It sits outside `public/`, so it never ends up in a build. The mock API must also trust Keycloak's tokens (`MOCK_API_TRUSTED_ISSUER`, see the root README). To use the Java services, set `apiBaseUrl` and `catalogGraphqlUrl` in that file to the local gateway, `http://localhost:8000` and `http://localhost:8000/catalog/graphql`; the gateway answers CORS for this dev server's origin.

In the cluster, the NGINX container writes this file from environment variables when it starts. The deployment is not part of this change.

## APIs used

| Call | Contract |
| --- | --- |
| `GET /v1/admin/orders?status&from&to`, `GET /v1/admin/orders/{id}` | `order-service.v1.yaml` |
| GraphQL `products`, `productsByIds`, `categories`, `createProduct`, `updateProduct` | `catalog.graphqls` |
| `GET`, `PUT /v1/admin/stock/{productId}` | `inventory-admin.v1.yaml` |
| `GET /v1/pick-jobs`, `POST /v1/pick-jobs/{id}/claim`, `POST /v1/pick-jobs/{id}/release`, `POST /v1/pick-jobs/{id}/packed` | `fulfillment-service.v1.yaml` |

## Commands

```bash
pnpm --filter admin-web dev       # :5174
pnpm --filter admin-web build     # static files in dist/
pnpm --filter admin-web test      # Vitest + Vue Test Utils
pnpm --filter admin-web lint      # TypeScript 7 check of .ts files
```
