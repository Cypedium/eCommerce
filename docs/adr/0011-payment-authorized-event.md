# ADR 0011: payment.authorized stops the saga timers

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

Three timers ended an unpaid order after 15 minutes: the payment deadline (payment-service), the saga timeout (order-service) and the reservation expiry (inventory-service). The last two learned about a payment only from `payment.captured`.

A shopper could therefore approve the payment in time and still lose the order. If the capture was slow (Klarna down, a crash, a delayed event), order-service cancelled the order and inventory-service released the stock. payment-service then captured the money anyway, because an authorized payment never expires (ADR 0005). The result was a charged shopper with a cancelled order, and refunds are P2.

## Decisions

1. **New fact `payment.authorized`**, published in the same transaction that moves the payment to `AUTHORIZED`. `payment.captured` or `payment.failed` always follows.
2. **order-service stores the time in `orders.payment_authorized_at`** (migration V2), and the saga timeout skips such orders. It is not a new order status: the shopper, the admin UI and the API contract are unaffected.
3. **inventory-service clears the reservation's `expires_at`.** The units are held until the payment is captured or fails. The column was already nullable, so there is no migration. A retried `ReserveStock` does not start the timer again.
4. **The payment deadline is 14 minutes, one less than the other two timers.** With equal deadlines, an approval in the last seconds would still lose the race against the cancellation. The minute covers the authorization call (at most 13 s) and the event's delivery.

This makes one exception to CLAUDE.md §6: an order with an authorized payment may stay in `STOCK_RESERVED` for more than 15 minutes. payment-service's sweep retries the capture until Klarna captures or refuses it.

Rejected:

- **A longer saga timeout.** It makes the loss rarer, but a longer Klarna outage still causes it, and it breaks the 15-minute rule for every unpaid order.
- **A `PAYMENT_AUTHORIZED` order status.** It would change the API contract and every UI for a state that normally lasts a second.

## Consequences

- If `payment.authorized` itself is delayed by more than the spare minute (Kafka down, for example), the order can still be cancelled and then paid. order-service logs that as an error for an admin, as before.
- **Accepted risk: a cancelled order can still be shipped** (added 2026-12-28).
  - It takes an order-service whose REST API works while its Kafka consumer is behind on both `payment.authorized` and `payment.captured`. The pick worker then reads `STOCK_RESERVED` and opens the pick job (it refuses only `CANCELLED` and `PAYMENT_FAILED`), and the saga timeout cancels the order afterwards.
  - The shopper has paid and gets the goods, but the order shows as cancelled and its stock was released, so it can be sold twice. The same error log tells an admin.
  - Rejected: opening a pick job only once the order shows as paid. After about 70 s of delay (three attempts, ADR 0006), every paid order would go to the dead-letter queue, which is worse than this rare case.
- If the capture cannot finish for a long time, the stock stays held for as long. That is intended: the shopper has approved the purchase.
- `PAYMENT_TIMEOUT` must stay at least a minute below `SAGA_TIMEOUT` and `RESERVATION_TTL`. Nothing checks this across services.
- Deploy order-service and inventory-service before payment-service. The topic must exist first.
