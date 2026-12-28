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
   - The authorization is committed before the capture starts (added 2026-12-28). A crash or rollback during capture leaves the payment `AUTHORIZED`, which never expires, so the capture is repeated instead of the order failing after the shopper was charged.
   - The shopper's approval (Klarna's authorization token) is committed before we ask for the Klarna order (added 2026-12-28). Klarna makes one order per token and returns it again for an identical request, so a lost answer is settled by repeating the request. The order data is therefore serialized in a fixed field order.
   - If the deadline passes first, the payment fails at once, so the stock is released on time. The sweep then repeats the request only to learn the Klarna order's ID, and cancels it. The token is removed when that is done.
3. **The status callback is verified without a signature.**
   - Klarna's HPP status callbacks are not signed, so CLAUDE.md §7's "verify the provider signature" cannot be met literally.
   - Instead, each payment's callback URL carries a 32-byte random secret, compared in constant time. A wrong secret gives 404.
   - The callback body is never trusted: payment-service asks Klarna for the session status with its own credentials.
   - A forged callback can therefore at most make us check a payment early.
   - `platform.security.public-paths` in platform-starter makes such paths token-free explicitly. Only payment-service uses it.
4. **A sweep job, not only callbacks.**
   - Every 10 s each open payment is advanced, with no limit per run (fixed 2026-12-28; before, only the 100 oldest were, so abandoned checkouts could hide newer payments).
   - A run handles two payments at a time per pod (configurable), and the next run starts 10 s after it ends. Many open payments or a slow Klarna therefore make a run longer.
   - That covers lost callbacks, Klarna outages and local runs, where Klarna cannot reach `localhost`.
   - Which Klarna errors are retried (changed 2026-12-28; before, every 4xx failed the payment):
     - 5xx, timeouts, 401, 408 and 429 are retried. They say nothing about the payment itself.
     - Any other 4xx fails the payment as `ERROR`, except on capture.
     - After a refused capture, payment-service reads the Klarna order first, because an earlier attempt may have gone through without its answer arriving. If the amount is captured, the payment is `CAPTURED`. If not, it is cancelled and fails as `ERROR`. If Klarna cannot say, the payment stays `AUTHORIZED` and is tried again.
   - The Kafka listeners do not wait for Klarna either (changed 2026-12-28). They commit the event and hand the payment to a bounded pool of four workers per pod. A slow Klarna used to block the partition, so later orders got no payment and could expire. Work the pool drops is found by the sweep, because the payment is already in the database.
   - Events and the sweep have separate pools, so a long sweep never delays new orders.
5. **Capture needs both the authorization and the stock reservation, in either order.**
   - The two arrive independently: the shopper's approval through Klarna, `inventory.stock-reserved` through Kafka.
   - Whichever comes second triggers the capture. A row lock per payment keeps it single.
6. **The deadline counts from the order's `placedAt`.**
   - It is 14 minutes, one less than order-service's saga timeout (CLAUDE.md §6), so that `payment.authorized` arrives before the order is cancelled (changed 2026-12-28, [ADR 0011](0011-payment-authorized-event.md)). Before, both were 15 minutes.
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
- An unused Klarna authorization can still be left behind if Klarna refuses to repeat its answer: its tokens last 60 minutes, and its documentation does not say whether a repeat works after that. No money is taken, the error log names the payment, and the authorization expires at Klarna.
- Refunds (CLAUDE.md §4) are P2. A payment captured after an order was cancelled is left for an admin, as in ADR 0004.
- The service starts only with Klarna credentials unless the simulator is chosen, so a misconfigured cluster fails at startup rather than at the first order.
