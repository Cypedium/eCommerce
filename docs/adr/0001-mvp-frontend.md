# ADR 0001: MVP frontend structure and tooling

- Status: Proposed
- Date: 2026-12-15

## Context

The MVP needs a Nuxt storefront and a Vue admin app (CLAUDE.md §2, §4) before the Java services exist. Some pinned tools do not yet work together.

## Decisions

1. **One pnpm workspace at the repo root** covering `frontend/storefront-web`, `frontend/admin-web`, `frontend/mock-api` and `frontend/packages/*`. Shared domain types and status labels live in `@shop/shared`.
2. **A local mock API** (`frontend/mock-api`) stands in for APIM, the services and the identity provider, so both apps can use their real OIDC and API code paths. It implements the contracts in `libs/contracts` and is never deployed.
3. **The storefront BFF calls catalog GraphQL with `fetch`, not Apollo Client.** All GraphQL runs on the Nuxt server, where Apollo's cache and reactivity add nothing. Apollo Client can come back if the browser ever queries GraphQL directly.
4. **Pinia in Nuxt without `@pinia/nuxt`.** A ten-line plugin installs Pinia and hands state over in the payload, so the module is not needed.
5. **`pnpm lint` is a TypeScript 7 type check.** TypeScript 7 no longer ships the JavaScript compiler API, so `vue-tsc` and `typescript-eslint` (peer range `<6.1`) do not run on it. Logic lives in `.ts` modules, which are type-checked and unit-tested. `.vue` templates are compiled by Vite but not type-checked. Add ESLint and `vue-tsc` back when they support TypeScript 7. Decided 2026-12-16: keep the type check only for now rather than switch to oxlint or Biome (weaker Vue support) or pin TypeScript back to 5.x (breaks the pinned stack).
6. **Admin stock API (approved 2026-12-16)**: `PUT /v1/admin/stock/{productId}` on inventory-service (`libs/contracts/openapi/inventory-admin.v1.yaml`) for user story 6, `admin` role only. Besides it, inventory-service exposes only gRPC. Rejected: no stock editing in the MVP (admins could not manage stock), and a RabbitMQ command (an admin would wait on an asynchronous result, against "synchronous only where the user is waiting"). Extended 2026-12-28 (approved): `GET` on the same path returns the current level, and the `PUT` takes an optional `expectedOnHand`. A mismatch is refused with 409, so units sold while the admin counts are not put back on sale.
   - Product edits work the same way (approved 2026-12-28): a product has a `version`, and `updateProduct` takes an optional `expectedVersion`. If two admins have the same product open, the second save is refused instead of silently undoing the first, price included.
7. **Coverage with `@vitest/coverage-v8`** (added 2026-12-16, pinned to the Vitest version). `pnpm test:coverage` measures line coverage over every logic `.ts` module, not only the files the tests import, and fails below 70% (CLAUDE.md §9). Entry points (`main.ts`) and `.vue` templates are excluded; templates are left to the end-to-end tests. Java services will use the JaCoCo Maven plugin with the same 70% rule. `pnpm test` stays separate so the threshold does not hide test results.

## Consequences

- The apps run and can be demoed end to end with `pnpm dev:mock-api` and no Docker.
- Templates have no type checking until the tooling catches up with TypeScript 7.
- Line coverage on 2026-12-16: shared 94%, mock-api 75%, admin-web 96%, storefront-web 99%. The storefront BFF tests run the real route handlers in an h3 app with a fake identity provider and API (`frontend/storefront-web/test/support/bff.ts`). Server-only branches guarded by `import.meta.server` are left to the end-to-end tests.
- The mock can drift from the real services. Contract tests (`tests/contract`) remain the source of truth once the services exist.
