# ADR 0013: notification-service: order emails

- **Status:** Accepted
- **Date:** 2026-12-29

## Context

The shopper should hear by email that the order is confirmed, and later that it has shipped. CLAUDE.md §4 gives notification-service the templates, a delivery log and the RabbitMQ queue `notify.email`. The events that trigger the emails carry no address, on purpose: Kafka events hold no personal data.

## Decisions

1. **Two emails per order, in English:** *Order confirmed* on `payment.captured` and *Order shipped* on `fulfillment.shipped`. They go to the account's email (`customerEmail`).
2. **notification-service turns the facts into work itself.** It consumes the two Kafka topics and queues its own `notify.email` messages, as fulfillment-service does with pick jobs ([ADR 0006](0006-fulfillment-service.md)). No other service needs to know that emails exist.
3. **The order is read when the email is sent**, from order-service's `GET /v1/admin/orders/{id}` with scope `orders.read`. The queue holds only the order ID, the email type and the tracking details. The address is never stored, logged or queued here.
4. **Each email is sent at most once per order, except after a crash.** The delivery log has one row per order and email type. It is written first, in the same transaction as the sending, so a second worker waits and then skips. If the service dies after the mail server accepted the email but before the commit, the email is sent again: a duplicate is better than a lost confirmation.
5. **Retries wait 1 minute, then 10 minutes, then the dead-letter queue.** That is longer than for pick jobs, so a short mail outage needs no operator. A malformed address, or one the server refuses for good, goes to the dead-letter queue at once.
6. **Events older than 24 hours are skipped.** Otherwise the first start, or a replay of the topics, would email shoppers about old orders.
7. **A paid order that was already cancelled gets no confirmation.** It is logged as an error for an admin to refund.
8. **Plain SMTP through `spring-boot-starter-mail`, templates in Thymeleaf.** Locally Mailpit catches every email. In Azure, Communication Services Email accepts SMTP, so only settings change. That has not been tried yet.

Rejected:

- **Put the address in the events or the queue.** It would spread personal data to every consumer, to Kafka's 7 days of history and to dead-letter queues.
- **Let order-service queue the emails.** It would tie the order saga to notifications, against "facts on Kafka, commands on RabbitMQ".
- **Write the log after sending, or in its own transaction before it.** The first lets two workers send the same email. The second loses the email if the service dies in between.
- **A mail provider's own API.** SMTP works with Mailpit and with Azure, without a vendor library.

## Consequences

- Sending holds a database connection while the mail server answers. The SMTP timeouts limit each wait (5 s to connect, 10 s per read or write), and emails are sent one at a time per pod.
- If order-service or the mail server is down for more than about 11 minutes, emails end up in `notify.email.dlq`. An operator moves them back; nothing raises an alert yet.
- An email that the mail server accepts but that bounces later is not noticed.
- A new email type needs a value in `EmailType`, a template pair, a trigger and an entry in the `notify.email` contract.
