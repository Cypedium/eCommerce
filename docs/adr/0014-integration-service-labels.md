# ADR 0014: integration-service books shipping labels

- **Status:** Accepted
- **Date:** 2026-12-29

## Context

fulfillment-service asks for a label with `label.request` on RabbitMQ and waits for `label.result` ([ADR 0006](0006-fulfillment-service.md)). Until now a simulator inside fulfillment-service answered. The PRD's flow is: integration-service → Logic App → PostNord. The Logic App and the PostNord sandbox come in a later change, when their technical details are known.

A label costs money. Unlike an email, a second one is worse than a delay.

## Decisions

1. **integration-service consumes `label.request` and calls a carrier workflow over HTTP.** The call has its own contract, [carrier-workflow.v1.yaml](../../libs/contracts/openapi/carrier-workflow.v1.yaml), and passes on the `label.request` body unchanged. A new carrier is a new workflow, not new Java code.
2. **The booking is recorded before the carrier is asked** (`label_booking`, one row per order). No transaction is open during the call. A repeated request gets the stored label again.
3. **The answer's status code must tell whether a label can exist:**

   | Answer | Meaning | What happens |
   | --- | --- | --- |
   | 2xx with a tracking number | Booked | Stored, then `label.result` |
   | 400, 422 | Refused, nothing booked | Dead-letter queue at once |
   | Other 4xx except 408, 503, cannot connect | Nothing booked | Retried after 1 min and 10 min, then the dead-letter queue |
   | Anything else, or no answer in 30 s | **Unknown** | Dead-letter queue at once, and nothing more is booked until a person has checked |

   A booking that the service died in is also unknown. It is found when RabbitMQ delivers the request again.
4. **The HTTP client never repeats a request by itself.** Java's older HttpURLConnection, which platform-starter's `ServiceRestClients` uses, sends a POST again when a connection breaks. integration-service therefore uses the newer HttpClient.
5. **The simulator moves here from fulfillment-service** (`CARRIER_MODE=simulator`, the default in the `local` profile). With two consumers on `label.request`, each would get some of the orders. Outside that profile the service does not start without a workflow URL, so a cluster cannot hand out made-up tracking numbers by mistake.
6. **The bridge from Kafka to Service Bus and Event Grid waits.** The PRD places its uses in P2 and P3, and nothing would read the messages today.

Rejected:

- **Retry after an unknown outcome.** It would book two labels whenever the carrier is slow. This can change if PostNord turns out to reject duplicates itself.
- **Mark the booking only after the call.** A crash in between would leave no trace, and the redelivered request would book again.
- **Call PostNord directly from Java.** It departs from the PRD's flow, where partner workflows live in Logic Apps.

## Consequences

- An order with an unknown booking stays `PACKED` until someone follows the steps in the [service README](../../services/integration-service/README.md#when-the-outcome-is-unknown). The service logs an error, and the admin app shows the order as stuck after 15 minutes (added 2026-12-29).
- fulfillment-service no longer reaches "Shipped" on its own locally: integration-service must run too.
- The workflow must keep to the status code rules. Answering 500 when nothing was booked is safe but needs a person; answering 503 when a label was booked gives two labels.
- A Postgres volume created earlier needs the `integration` database added (one command, see the service README).
