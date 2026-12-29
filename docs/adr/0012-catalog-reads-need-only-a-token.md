# ADR 0012: Catalog reads need only a valid token

- **Status:** Accepted
- **Date:** 2026-12-29

## Context

CLAUDE.md §7 says that every service checks scopes or roles with `@PreAuthorize`. catalog-service does so for its two mutations (`admin`), but its queries accept any valid token. The Keycloak realm has a `catalog.read` scope, which the storefront BFF, order-service and fulfillment-service request, but catalog-service never checks it. A review asked whether that is intended.

Who reads the catalog:

- the storefront BFF, order-service and fulfillment-service, with client-credentials tokens that carry `catalog.read`
- admin-web, with the admin's own token: a role, but no `catalog.read`

The storefront shows names, prices, photos and stock to visitors who are not signed in, so this data is already public.

## Decisions

1. **Any valid token may read the catalog**, whatever its role or scope. Without a valid token the answer is still 401.
2. **Writes need the `admin` role**, checked with `@PreAuthorize` on each mutation.
3. **Services keep requesting `catalog.read`.** It documents what each client is for, and lets us start checking it later without changing the clients.

Rejected:

- **Require `catalog.read` or a role.** Every caller we have would pass, so it would protect nothing that is not already public, and each new client would be one more thing to configure.
- **Allow reads without a token.** It would break the rule that every endpoint needs one, and let anyone call the service directly instead of through the cached storefront.

## Consequences

- Everything in the `Product` type must be fit for the public. **Before adding a field that is not** (a purchase price, a supplier, an unpublished product), protect that field or query with its own role check, or replace this decision.
- `Product.version` is readable by everyone. It reveals only how often a product was edited.
- A signed-in customer can query the catalog directly with their own token. The query cost limit keeps one request from taking all database connections; limiting the number of requests is left to APIM.
