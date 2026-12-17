# ADR 0005: payment-service and Klarna

- **Status:** Accepted
- **Date:** 2026-12-17

## Context

payment-service owns payments and refunds (CLAUDE.md §4). It reacts to `order.placed` and starts payment authorization. When it sees `inventory.stock-reserved` it captures the payment. CLAUDE.md fixes Klarna in test mode as the provider and SAQ A (provider-hosted card entry). It allows one unauthenticated endpoint, the Klarna webhook, "which must verify the provider signature". It does not say how the shopper reaches the payment page or how this is run without Klarna credentials.

## Decisions

1. **The pay link is created asynchronously, and the storefront polls for it.**
   - Checkout (order-service) answers as soon as stock is reserved and `order.placed` is in the outbox.
   - payment-service opens the Klarna session when it consumes `order.placed`.
   - The storefront polls `GET /v1/payments/{orderId}` until `nextAction` holds the page, usually within one or two seconds.
   - A synchronous call from checkout to payment-service was rejected. It would put Klarna on the checkout path and couple two services that otherwise talk only through events (CLAUDE.md §5).
2. **Klarna Hosted Payment Page on top of the Payments API.**
   - The shopper enters card or bank details only on Klarna's page (SAQ A).
   - After approval we create the Klarna order from the authorization token. The fraud status must be `ACCEPTED`: anything else cancels the Klarna order and fails the payment as `REJECTED`.
   - Capture goes through Order Management with `Klarna-Idempotency-Key: capture-<paymentId>`, so a retried capture never charges twice.
3. **The status callback is verified without a signature.**
   - Klarna's HPP status callbacks are not signed, so CLAUDE.md §7's "verify the provider signature" cannot be met literally.
   - Instead, each payment's callback URL carries a 32-byte random secret, compared in constant time. A wrong secret gives 404.
   - The callback body is never trusted: payment-service asks Klarna for the session status with its own credentials.
   - A forged callback can therefore at most make us check a payment early.
   - `platform.security.public-paths` in platform-starter makes such paths token-free explicitly. Only payment-service uses it.
4. **A sweep job, not only callbacks.**
   - Every 10 s each open payment is advanced.
   - That covers lost callbacks, Klarna outages (5xx and timeouts are retried; 4xx fails the payment as `ERROR`) and local runs, where Klarna cannot reach `localhost`.
5. **Capture needs both the authorization and the stock reservation, in either order.**
   - The two arrive independently: the shopper's approval through Klarna, `inventory.stock-reserved` through Kafka.
   - Whichever comes second triggers the capture. A row lock per payment keeps it single.
6. **The deadline counts from the order's `placedAt`.**
   - The rule is the same 15 minutes as order-service's saga timeout (CLAUDE.md §6), so both give up at the same time.
   - A late or replayed `order.placed` never opens a new payment window. It fails as `EXPIRED` without a Klarna session.
   - An approval that arrives after the deadline is not used.
   - An authorized payment never expires: capture only waits for stock.
7. **A local simulator stands in for Klarna** (`PAYMENT_PROVIDER=simulator`, the default in the `local` profile).
   - It is a page on payment-service with Approve and Decline buttons, so the whole saga runs without Klarna credentials.
   - The page needs no token and exists only with this provider.
   - `PAYMENT_PROVIDER=klarna` with Playground credentials switches to the real Klarna Playground.
8. **Prices include 25% Swedish VAT.**
   - Klarna needs the tax amount per line. The catalog has no tax data and tax engines are out of scope (CLAUDE.md §11), so the rate is fixed in configuration.
   - VAT is computed per line, and the order total is the sum of the lines, as Klarna requires.
9. **No personal data at Klarna from us.** We send order lines and our order references only. The shopper gives Klarna their own details on Klarna's page.

## Consequences

- The storefront and the mock API must change: after checkout, poll `GET /v1/payments/{orderId}` and redirect to `nextAction.url`. Until then, the payment page has to be opened by hand. That change comes on a later branch.
- The Klarna adapter is tested against a fake that follows Klarna's documented API. It has not yet run against the real Playground, because no credentials exist yet. The first run with credentials is the real check.
- Refunds (CLAUDE.md §4) are P2. A payment captured after an order was cancelled is left for an admin, as in ADR 0004.
- The service starts only with Klarna credentials unless the simulator is chosen, so a misconfigured cluster fails at startup rather than at the first order.
