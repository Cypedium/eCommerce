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
5. **`pnpm lint` is a TypeScript 7 type check.** TypeScript 7 no longer ships the JavaScript compiler API, so `vue-tsc` and `typescript-eslint` (peer range `<6.1`) do not run on it. Logic lives in `.ts` modules, which are type-checked and unit-tested. `.vue` templates are compiled by Vite but not type-checked. Add ESLint and `vue-tsc` back when they support TypeScript 7.
6. **Proposed admin stock API**: `PUT /v1/admin/stock/{productId}` on inventory-service (`libs/contracts/openapi/inventory-admin.v1.yaml`) for user story 6. inventory-service otherwise exposes only gRPC. This needs approval before the backend builds it.

## Consequences

- The apps run and can be demoed end to end with `pnpm dev:mock-api` and no Docker.
- Templates have no type checking until the tooling catches up with TypeScript 7.
- The mock can drift from the real services. Contract tests (`tests/contract`) remain the source of truth once the services exist.
