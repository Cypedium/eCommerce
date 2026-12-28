# ADR 0004: order-service checkout

- **Status:** Accepted
- **Date:** 2026-12-17

## Context

order-service owns carts, checkout and the order saga's state (CLAUDE.md §4). At checkout it has to know the real product names and prices, reserve stock while the shopper waits, and leave the rest to events. CLAUDE.md fixes the protocols and the reliability rules. It does not say how order-service gets product data, how retries are made idempotent, or what the saga timeout applies to.

## Decisions

1. **Product data comes from catalog-service's GraphQL API.**
   - order-service calls the existing `productsByIds` query with its own client-credentials token (`catalog.read`).
   - Prices are always read fresh, never taken from the browser.
   - This widens CLAUDE.md §5 ("GraphQL for the storefront only") to server-side catalog reads. A local product copy fed by a new `catalog.product-changed` event was rejected for the MVP: more moving parts before the first checkout works.
2. **Carts live in Redis**, one hash per shopper (`cart:<sub>`).
   - Fields: `q:<productId>` holds the quantity and `o:<productId>` the order in which lines were added.
   - Every change is one atomic Redis command, so concurrent "add" clicks never lose an update.
   - An untouched cart expires after 30 days. Limits: at most 50 lines and 99 of each product.
3. **The order ID is derived from the shopper and the Idempotency-Key** (`UUID.nameUUIDFromBytes(sub + key)`).
   - A retried checkout finds the order it created and returns it with 201. If the cart still holds exactly what was ordered, the first attempt did not get to empty it, so the retry does (added 2026-12-28). Any other cart is kept.
   - inventory-service is idempotent by order ID, so a retry after "not enough stock" also gets its first answer back.
   - If the first attempt reserved stock but created no order, and that reservation has ended or the cart has changed, the retry gets a 409 (added 2026-12-28). The storefront starts a new attempt with a new key after any 409.
   - Concurrent duplicates hit the primary key; the loser returns the winner's order.
   - Nothing extra is stored. The same key from another shopper is a different order.
4. **The order is written only after the reservation succeeds**, in status `STOCK_RESERVED`, with `PLACED` first in its history. The order row and `order.placed` share one transaction (outbox). order-service does not consume `inventory.stock-reserved`: it already knows the outcome, and the event could arrive before the order row commits.
5. **No personal data in events.** `order.placed` carries IDs, lines, prices and the return URL, but no email or address. Services that need them (fulfillment's shipping label) will ask order-service over its API.
6. **`returnUrl` must be one of the storefront's origins** (`STOREFRONT_ORIGINS`), without user info or fragment. order-service adds the `orderId` query parameter. The payment page therefore cannot be turned into an open redirect.
7. **The saga timeout covers only orders waiting for payment** (`PLACED`, `STOCK_RESERVED`).
   - After 15 minutes they are cancelled and their stock released over gRPC. inventory-service also expires the reservation on its own.
   - Orders with an authorized payment are not cancelled either ([ADR 0011](0011-payment-authorized-event.md)).
   - Paid orders are never cancelled by the timer. Packing is a manual step and may take hours.
8. **Forward-only state changes.**
   - Each saga step checks the current status, so stale and duplicate events change nothing.
   - Events on different topics can overtake each other. `PACKED` and `SHIPPED` are therefore allowed from any earlier status that has not ended, including `STOCK_RESERVED` (added 2026-12-28). Only paid orders are packed, so the later event proves the payment. Ignoring it would lose it for good, because its event ID is already stored as processed.
   - An overtaken step is not added to the history when its event arrives late.
   - A payment captured after a cancellation is logged as an error for an admin; refunds are P2.
9. **Service tokens via Spring Security's OAuth2 client** (`spring-boot-starter-security-oauth2-client`).
   - The token is cached and renewed shortly before expiry.
   - It is attached to the GraphQL requests and, through Spring gRPC's `BearerTokenAuthenticationInterceptor`, to the gRPC calls.
   - The shopper's own token is never forwarded.

## Consequences

- Checkout depends on catalog-service and inventory-service being up. If either is down, or the login server gives order-service no token, the shopper gets 503 and can retry with the same key.
- Without payment-service, every local order is cancelled after 15 minutes. That is the intended behavior until Klarna test mode is in place.
- A Keycloak realm that predates the `order-service` client needs it added (admin console or `kcadm.sh`), or a reset with `docker compose down -v`.
