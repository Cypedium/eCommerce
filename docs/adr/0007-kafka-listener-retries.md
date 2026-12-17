# ADR 0007: Kafka listener retries

- Status: Accepted
- Date: 2026-12-17

## Context

When a Kafka listener throws, spring-kafka's default error handler tries the record ten times with no pause, then logs it and commits past it. A database or RabbitMQ outage of a few seconds is enough to skip a saga event this way. The order then stalls in its current state until the 15-minute saga timeout cancels it, even though nothing was wrong with the order.

fulfillment-service already replaced the default with a backoff handler (ADR 0006). The other four consumers (catalog, inventory, order, payment) still used the default.

All five listeners already follow one pattern:

- They validate and parse the event before any work.
- They log a malformed event without its payload and skip it.
- They treat an event for an unknown order or product as a no-op.

The only exceptions that reach the error handler are infrastructure failures, which heal on their own.

## Decisions

1. **One handler for every service, in platform-starter.**
   - `PlatformKafkaAutoConfiguration` registers a `DefaultErrorHandler` whenever spring-kafka is on the classpath.
   - Spring Boot's listener container factory picks it up.
   - A service that defines its own `CommonErrorHandler` replaces it.
2. **Exponential backoff with no limit.**
   - The handler waits 1 s, then doubles the wait each time, up to 1 min between attempts. It never gives up.
   - The record and the records behind it on the same partition wait their turn, so per-order ordering is kept.
   - The schedule is set with `platform.kafka.retry.initial-interval`, `multiplier` and `max-interval`.
   - The maximum must stay well below `max.poll.interval.ms` (5 min). Otherwise Kafka moves the partition to another pod during the wait.
3. **Every failed attempt is logged.**
   - spring-kafka itself reports only "Record in retry and not yet recovered", at INFO, without the cause.
   - A retry listener logs each attempt as a warning with topic, partition, offset, key and cause. The first warning carries the stack trace.
   - The payload is never logged.
4. **No dead-letter topic.**
   - Skipping a saga event to a dead-letter topic would strand the order just as the default handler does, only more visibly.
   - A record that fails only because of a bug blocks its partition until the fix is deployed. This is visible in the logs, and the cause is in the code, not in the data.
   - spring-kafka's non-retryable exceptions (deserialization and conversion errors) are still logged and skipped at once. Our listeners take `ConsumerRecord<String, String>` and parse the JSON themselves, so these do not occur in practice.

Rejected:

- **Keep the default handler.** It loses events during short outages.
- **Retry topics (`@RetryableTopic`).** They need extra topics per listener. They also move a failed record aside while later records for the same order go ahead, which breaks the per-order ordering the saga relies on.
- **Per-service handlers.** That copies the same code into each service, against CLAUDE.md §8.

## Consequences

- No saga event is skipped because a dependency was down. Each consumer resumes on its own when the dependency returns.
- Listeners must keep throwing only for failures that can heal. New listeners follow the existing pattern: validate first, skip malformed events, and treat unknown aggregates as no-ops.
- An outage shows up as a growing consumer lag and as repeated warnings, at most one a minute per stuck partition. Alerts on consumer lag come with the observability work.
