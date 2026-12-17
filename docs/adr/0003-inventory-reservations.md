# ADR 0003: Inventory reservations

- **Status:** Accepted
- **Date:** 2026-12-17

## Context

inventory-service is the first service on the checkout path (CLAUDE.md §6). It must reserve stock synchronously for order-service and never sell the last unit twice. It must also follow the saga on payment events. CLAUDE.md fixes the topics but not what a reservation becomes after payment, how retries behave, or what happens to a late payment.

## Decisions

1. **One reservation per order, all or nothing.** `ReserveStock` holds every line or none, so the saga never deals with partial stock.
2. **Failed reservations are stored.** A retried `ReserveStock` with the same order ID returns the stored answer, success or failure, instead of checking stock again. Retries after a timeout are then safe, and `inventory.reservation-failed` is published once per order.
3. **`payment.captured` commits the reservation.** Units leave `on_hand` at capture, not at shipping. In the MVP, paid goods are sold goods; returns are out of scope.
4. **Late captures sell available stock.** A payment captured after the reservation was released or expired takes the units if they are still free. If they are gone, the service logs an error for an admin and does not oversell. Refunds belong to payment-service in a later phase.
5. **Expiry runs in every pod.** The job claims expired rows with `for update skip locked`, so pods share the work without leader election.
6. **Row locks in product-ID order.** Concurrent reservations lock stock rows sorted by product ID, which rules out deadlocks. The database also enforces `reserved ≤ on_hand`.
7. **Payment event schemas ahead of payment-service.** `payment.captured` and `payment.failed` v1 require only `orderId`. payment-service may add optional fields when it is built.

## Consequences

- order-service must use a new order ID to retry a checkout with different contents.
- Admins cannot set `on_hand` below the reserved units (409). They wait for the reservations to finish or expire.
- The Keycloak realm needs an order-service client with the `inventory.reserve` scope. It comes with order-service.
