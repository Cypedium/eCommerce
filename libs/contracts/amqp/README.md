# RabbitMQ contracts

Commands and work items on RabbitMQ, as JSON Schema: one file per queue and major version. RabbitMQ carries commands; facts go on Kafka ([events](../events/README.md), CLAUDE.md §5).

Every message has:

- **Body:** JSON (`content-type: application/json`), persistent delivery.
- **message-id:** the `orderId`. Consumers use it to do the work at most once per order (`notify.email`: once per order and email type).
- **x-attempt:** set by the consumer's retry step; absent on the first delivery and on dead letters, so an item that is moved back gets all its attempts again.

| Queue | Schema | Producer | Consumer | Reply to |
| --- | --- | --- | --- | --- |
| `fulfillment.pick` | [v1](fulfillment.pick.v1.schema.json) | fulfillment-service | fulfillment-service | — |
| `label.request` | [v1](label.request.v1.schema.json) | fulfillment-service | integration-service (locally the carrier simulator) | `label.result` |
| `label.result` | [v1](label.result.v1.schema.json) | integration-service (locally the carrier simulator) | fulfillment-service | — |
| `notify.email` | [v1](notify.email.v1.schema.json) | notification-service | notification-service | — |

## Topology

Messages are sent through the default exchange with the queue name as routing key. Each work queue is a plain durable classic queue without arguments, so producer and consumer declare it the same way.

Retries and dead letters belong to the consumer (CLAUDE.md §6: three attempts with exponential backoff, then a dead-letter queue):

| Name | Kind | Purpose |
| --- | --- | --- |
| `work.retry` | direct exchange | Routes a failed message to its wait queue |
| `<queue>.retry.1`, `<queue>.retry.2` | queue | Holds the message for its per-message TTL, then dead-letters it back to `<queue>` |
| `work.dead-letter` | direct exchange | Routes a message that failed three times, or can never succeed, to `<queue>.dlq` |
| `<queue>.dlq` | queue | Kept for an operator. Its headers say which exception stopped it (`x-failure`), never the message content. |

The rules are the same as for events: add optional fields only, ignore unknown fields, and use a new `.v2` queue for a breaking change.
