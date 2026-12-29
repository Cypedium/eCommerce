# ADR 0006: fulfillment-service, RabbitMQ work queues and the carrier simulator

- **Status:** Accepted
- **Date:** 2026-12-17

## Context

fulfillment-service owns pick jobs and shipments (CLAUDE.md §4). The saga has it react to `payment.captured` by enqueuing a pick job on RabbitMQ `fulfillment.pick`. It reacts to its own "packed" click with a label request, and publishes `fulfillment.shipped` once the carrier has a tracking number (PRD carrier flow).

Several things are not settled by CLAUDE.md or the PRD:

- **Data.** The warehouse needs each order's lines, SKUs and shipping address. Events carry no personal data (ADR 0004), and orders store no SKUs.
- **Retries.** RabbitMQ needs "a retry exchange (3 attempts, exponential backoff) + dead-letter queue", but its shape is not defined.
- **The label reply.** The PRD does not say how the label result reaches fulfillment-service.
- **The carrier.** integration-service and its Logic App do not exist yet.

## Decisions

1. **Order data comes from order-service and catalog-service, read by the pick worker.**
   - fulfillment-service calls order-service's existing `GET /v1/admin/orders/{orderId}` with its own client-credentials token. The endpoint now also accepts scope `orders.read`, held only by the new `fulfillment-service` Keycloak client. The list endpoint still needs the `admin` role.
   - SKUs come from catalog-service's `productsByIds` (`catalog.read`).
   - No order-service schema change and no personal data in events. Copying SKUs into orders at checkout was the rejected alternative.
2. **Kafka facts become RabbitMQ work without a dual write.**
   - The listeners for `payment.captured` and `fulfillment.packed` send one work item each and wait for RabbitMQ's publisher confirm. Only then does the event count as processed (platform `IdempotentConsumer`, by event-id).
   - If RabbitMQ is down, the Kafka record is retried with exponential backoff and never skipped.
   - RabbitMQ also confirms a message that no queue received. Messages are therefore sent as `mandatory`, and a returned one counts as not sent: the service declares its queues again and resends once (added 2026-12-28). The same holds for the retry and dead-letter copies in decision 3.
   - The work itself is idempotent by order ID (a unique pick job and shipment per order), so a duplicate item changes nothing.
3. **Retries belong to the consumer, through a retry exchange and per-attempt wait queues.**
   - A failed item is copied, with an `x-attempt` header and a per-message expiry (10 s, then 1 min), via the `work.retry` exchange to `<queue>.retry.<n>`. That queue dead-letters it back to `<queue>` when it expires.
   - After the third attempt, or at once for a malformed or impossible item, it is copied via `work.dead-letter` to `<queue>.dlq` with the exception class in `x-failure`.
   - The work queues themselves carry no arguments, so producer and consumer declare them identically. Changing a delay never conflicts with a declared queue.
   - Spring AMQP's in-memory retry was rejected: it blocks the consumer during the backoff and leaves no trace in the broker.
   - The helpers are in platform-starter (`se.aurellgoods.platform.work`), so notification-service can use them too (moved from fulfillment-service 2026-12-29). The starter also sets the RabbitMQ publisher settings they depend on, so that a service cannot forget them and lose work silently.
4. **The label reply comes back on RabbitMQ.**
   - `label.request` carries the address and `reply-to: label.result`. The consumer answers there with carrier, tracking number and optional links. fulfillment-service stores them and publishes `fulfillment.shipped`.
   - A label that cannot be booked stays in `label.request.dlq` for an operator.
   - The messages are versioned JSON Schemas in `libs/contracts/amqp`.
5. **fulfillment-service consumes its own `fulfillment.packed`.**
   - The packed click writes the status and the event in one transaction (outbox). The label request is derived from the event, the same way as the pick job.
   - The address stays in fulfillment-service's database and RabbitMQ; it never goes to Kafka.
6. **A local carrier simulator stands in for integration-service** (moved to integration-service 2026-12-29, [ADR 0014](0014-integration-service-labels.md)) (`fulfillment.carrier-simulator`, on in the `local` profile only).
   - It consumes `label.request` and answers with a PostNord-style tracking number (`PN#########SE`) and no tracking link, so local orders reach "Shipped" today.
   - integration-service replaces it later without changes to fulfillment-service.
   - Calling the PostNord sandbox directly from fulfillment-service was rejected: it diverges from the PRD's Logic App flow.
7. **The pick queue is FUL-1 as the mock API already implements it.**
   - One worker holds a job (a row lock serializes claims).
   - Claim and packed are idempotent for the holder.
   - A packed job leaves the queue.
   - Admins can see the queue but not pick.
   - The worker who holds a job can release it back to the queue, and an admin can release any claimed job (added 2026-12-28). Otherwise an order would wait for a worker who has gone home. Rejected: a claim that expires by itself, because the first worker may still be packing the order when a second one gets it.
8. **Paid but cancelled orders get no pick job.** If order-service shows `CANCELLED` or `PAYMENT_FAILED` when the pick worker reads the order, it logs an error for an admin, as in ADR 0004. Refunds are P2.

## Consequences

- Picking depends on order-service and catalog-service being up within about 70 s of a capture (three attempts). After that the item waits in `fulfillment.pick.dlq` until an operator moves it back. A dependency that restarts within that window loses nothing.
- integration-service must consume `label.request`, deduplicate by `message-id` (the order ID: book at most one label per order), and answer on the `reply-to` queue. It owns the retry and dead-letter queues of `label.request`.
- An existing Keycloak realm needs the `orders.read` scope and the `fulfillment-service` client added, or a reset with `docker compose down -v`. `.env` needs `KC_FULFILLMENT_SERVICE_CLIENT_SECRET`.
- The storefront and admin app still talk to the mock API. Pointing them at the Java services is a later branch.
