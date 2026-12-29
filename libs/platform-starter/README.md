# platform-starter

Shared Spring Boot auto-configuration for every Java service. Add the dependency and a service gets the security, error-handling and reliability rules from [CLAUDE.md](../../CLAUDE.md) §6–8 without copying code. Decisions: [ADR 0002](../../docs/adr/0002-outbox-events-and-health-probes.md), [ADR 0007](../../docs/adr/0007-kafka-listener-retries.md).

```xml
<dependency>
  <groupId>se.Aurellgoods</groupId>
  <artifactId>platform-starter</artifactId>
  <version>${project.version}</version>
</dependency>
```

## What it does

| Concern | Behavior |
| --- | --- |
| Authentication | OAuth2 resource server. Every request needs a valid bearer token, except paths listed in `platform.security.public-paths`: RS256 signature from the issuer's JWKS, `iss`, `exp`/`nbf` and `aud` (must contain `shop-api`) are checked. Keys are loaded while the service starts (`JwtDecoderWarmUp`, before it reports ready, at most 5 s), so the first request does not pay for them. A service still starts when the IdP is down or slow: the keys are then loaded on the first request. |
| Roles and scopes | The flat `roles` claim becomes `ROLE_<role>` (`@PreAuthorize("hasRole('admin')")`). `scope` (Keycloak) or `scp` (Entra) becomes `SCOPE_<scope>`. `Authentication.getName()` is the token's `sub`. |
| Method security | `@PreAuthorize` is enabled. |
| Sessions | Stateless: no session, no cookie, CSRF off (bearer tokens only). |
| 401 / 403 | RFC 7807 `application/problem+json`, with a `WWW-Authenticate: Bearer` challenge. The token is never echoed. |
| Errors | `@RestControllerAdvice` returns problem details. Bean Validation failures give 400 with `errors: [{field, message}]` and no rejected values. `@PreAuthorize` denials give 403. `NotFoundException("Order")` gives 404 `Order not found.`; `ResourceIds.uuid(id, "Order")` parses a path ID and throws that same 404 for anything that is not a UUID (take the path variable as a `String` and parse inside the method: `@PathVariable UUID` is converted before `@PreAuthorize`, so a wrong role would get 400 instead of 403). Anything unexpected gives 500 with a fixed message (the exception is logged, not returned). |
| Health probes | Actuator is included. `/actuator/health/**` needs no token only when it is served on a separate `management.server.port`. Everything else, including health on the application port, needs a token. |
| Platform schema | With JDBC and Flyway on the classpath, the `outbox` and `processed_event` tables are migrated into a `platform` schema with their own Flyway history, separate from the service's migrations. |
| Idempotent consumers | `IdempotentConsumer.runOnce(consumer, eventId, handler)` runs the handler once per event and consumer, inside the caller's transaction. Processed event IDs are kept for 30 days, then deleted every hour in batches (`ProcessedEventCleanup`, in every pod), so the table stops growing. Keep the retention longer than the Kafka topics' retention (Kafka's default is 7 days): a duplicate can only arrive while its record is still in Kafka. |
| Transactional outbox | With Kafka on the classpath too, `Outbox.publish(topic, key, eventType, payload)` writes the event in the caller's transaction. `OutboxRelay` sends it to Kafka after commit, in order, at least once, from one pod at a time. The commit wakes the relay in the same pod, so the event leaves at once instead of at the next poll. `occurred-at` is the pod's clock, unless the caller passes its own time: needed when consumers use it to find the newest event, because pods' clocks differ. |
| Virtual threads | `spring.threads.virtual.enabled` defaults to `true`: requests, `@Scheduled` jobs and Kafka and RabbitMQ listeners run on virtual threads, so requests waiting on the database, HTTP or gRPC no longer use up a fixed thread pool. The database pool (Hikari, 10 connections by default) still limits concurrent queries. Set by `PlatformDefaults` as a default property, so a service can turn it off. |
| Calls to other services | With `spring-boot-starter-security-oauth2-client` in the service and a client-credentials registration, `ServiceToken` gives the service's own access token (cached until shortly before it expires, usable from listeners and jobs) and `ServiceRestClients.create(baseUrl)` builds a `RestClient` with timeouts and that token as `Authorization: Bearer`. The registration's id defaults to `spring.application.name`; the service fails to start if it is missing. For gRPC, pass `token::value` to Spring gRPC's `BearerTokenAuthenticationInterceptor`. |
| Kafka listener retries | With Kafka on the classpath, a listener that throws gets the record again with exponential backoff (1 s, doubling, at most 1 min apart) and no attempt limit, instead of spring-kafka's ten immediate tries and skip. The records behind it on the partition wait, so per-key order is kept. Each failed attempt is logged as a warning with topic, partition, offset, key and cause, never the payload. |
| RabbitMQ work queues | With `spring-boot-starter-rabbitmq` in the service, `WorkPublisher.send(queue, messageId, payload, replyTo)` sends a work item and returns only when RabbitMQ has queued it; if the queue is gone, the topology is declared again and the item sent once more. `WorkRunner.run(message, work)` retries a failed item through wait queues (10 s, then 1 min) and then moves it to `<queue>.dlq`. A `PermanentFailure` goes there at once. The publisher settings this needs (confirms, returns, mandatory) are set by `PlatformDefaults`: do not turn them off. Decision: [ADR 0006](../../docs/adr/0006-fulfillment-service.md). |

## Configuration

| Property | Default | Meaning |
| --- | --- | --- |
| `spring.threads.virtual.enabled` | `true` (set by the starter) | Run requests, jobs and listeners on virtual threads. |
| `platform.security.issuer-uri` | — (required) | OIDC issuer, e.g. `http://localhost:8080/realms/shop`. The service fails to start without it. |
| `platform.security.audience` | `shop-api` | Value the `aud` claim must contain. |
| `platform.security.public-paths` | none | Ant-style paths that need no token, such as a payment provider's webhook. Each one must check its caller another way; CLAUDE.md §7 allows only the Klarna webhook. |
| `platform.outbox.enabled` | `true` | Turn the outbox and relay off. |
| `platform.outbox.poll-interval` | `500ms` | Pause between relay runs when the outbox is empty. Only the fallback: a commit that wrote an event wakes the relay at once. |
| `platform.outbox.batch-size` | `100` | Events per relay transaction. |
| `platform.outbox.send-timeout` | `10s` | Wait for Kafka acknowledgements before rolling back and retrying. |
| `platform.outbox.retention` | `7d` | Keep published rows this long. |
| `platform.outbox.cleanup-interval` | `1h` | How often old published rows are deleted. |
| `platform.processed-events.retention` | `30d` | Keep processed event IDs this long. Must exceed the Kafka topics' retention. |
| `platform.processed-events.cleanup-interval` | `1h` | How often expired IDs are deleted. |
| `platform.processed-events.batch-size` | `10000` | Rows per delete statement, so a cleanup never holds a long lock. |
| `platform.service-client.registration-id` | `spring.application.name` | OAuth2 client registration for the service's own token. |
| `platform.service-client.connect-timeout` | `2s` | Connect timeout of `ServiceRestClients` and of the request for the service's token. |
| `platform.service-client.read-timeout` | `3s` | Read timeout of `ServiceRestClients` and of the token request. `create(baseUrl, readTimeout)` overrides it per client, not for the token. |
| `platform.kafka.retry.initial-interval` | `1s` | Wait before a failed record's second attempt. |
| `platform.kafka.retry.multiplier` | `2.0` | Factor applied to the wait after each failure. |
| `platform.kafka.retry.max-interval` | `1m` | Longest wait between attempts. Keep it well below `max.poll.interval.ms` (5 min), or Kafka moves the partition to another pod. |
| `platform.work.retry-delays` | `10s,1m` | Waits before the second, third, … attempt of a RabbitMQ work item. One more attempt than delays, then the dead-letter queue. The number of delays is the number of wait queues; removing one leaves an unused queue behind. |

Recommended for every service, so Kubernetes can probe it without a token:

```yaml
management:
  server:
    port: 8081            # cluster-internal only; never route it through the Service/APIM
  endpoint:
    health:
      probes:
        enabled: true     # /actuator/health/liveness and /readiness
```

## Using the outbox

A service adds the optional dependencies it needs:

```xml
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-data-jpa</artifactId></dependency> <!-- or -jdbc -->
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-flyway</artifactId></dependency>
<dependency><groupId>org.flywaydb</groupId><artifactId>flyway-database-postgresql</artifactId></dependency>
<dependency><groupId>org.postgresql</groupId><artifactId>postgresql</artifactId><scope>runtime</scope></dependency>
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-kafka</artifactId></dependency>
```

```java
@Transactional
public Order place(Cart cart) {
    Order order = orders.save(Order.from(cart));
    outbox.publish("order.placed", order.id().toString(), "OrderPlaced", OrderPlaced.of(order));
    return order;
}

@KafkaListener(topics = "order.placed")
@Transactional
public void on(ConsumerRecord<String, String> record) {
    idempotentConsumer.runOnce("payment-service.order-placed", EventHeaders.eventId(record.headers()),
            () -> payments.authorize(record.key(), record.value()));
}
```

Each Kafka record carries the aggregate ID as key, the JSON payload as value, and the headers `event-id`, `event-type` and `occurred-at`.

A listener throws only for failures that can heal, such as the database or a broker being down: the record is then retried until it succeeds. It validates the event first and logs and skips a malformed one, and treats an event for an unknown aggregate as a no-op. A record that always fails would block its partition.

## Using work queues

Declare the queues once. The starter adds the exchanges, and `consumedQueue` adds the wait queues and the dead-letter queue:

```java
@Bean
Declarables queues(WorkTopology topology) {
    List<Declarable> queues = topology.consumedQueue("fulfillment.pick");   // consumed here
    queues.add(WorkTopology.workQueue("label.request"));                    // only sent to
    return new Declarables(queues);
}

@RabbitListener(queues = "fulfillment.pick")
public void onPick(Message message) {
    runner.run(message, this::openPickJob);   // throw PermanentFailure for an item that can never succeed
}
```

An item can arrive twice, so the work must be idempotent, for example through a unique order ID. The queue layout is in [libs/contracts/amqp](../contracts/amqp/README.md).

## Overriding

Every bean backs off if the service defines its own:

- `SecurityFilterChain`: for a different rule, such as payment-service's Klarna webhook, which must verify the provider's signature instead of a token.
- `JwtDecoder`, `PlatformJwtAuthenticationConverter`.
- Any `ResponseEntityExceptionHandler` replaces `PlatformExceptionHandler`.
- Any Kafka `CommonErrorHandler` replaces the backoff handler.
- `OAuth2AuthorizedClientManager`, `ServiceToken`, `ServiceRestClients`.
- `WorkTopology`, `WorkPublisher`, `WorkRunner`.

## Not yet included

- Avro payloads and a schema registry. Events are JSON until then (ADR 0002).
- Tracing. The OpenTelemetry Java agent is attached to the container image, so no code is needed here.

## Tests

`../../mvnw verify -pl libs/platform-starter` starts a real server with a test app, runs a local OIDC issuer (JDK HTTP server and JWKS), and calls it with real signed tokens: missing, malformed, wrong audience, wrong issuer, expired, unknown key, wrong role, validation and unexpected errors. `HealthProbeTest` checks the management-port rule. `PlatformDefaultsTest` checks the starter's default properties and that a service setting overrides them; the test app also confirms requests run on virtual threads.

`OutboxIT`, `OutboxWakeUpIT` and `KafkaRetryIT` (Failsafe, need Docker) share one Postgres 19 and one Kafka 4.4 from [test-support](../test-support/README.md). `OutboxIT` checks:

- committed events arrive with their key, headers (also a given `occurred-at`) and payload
- rolled-back events never arrive
- events for one key arrive in order
- only the pod holding the lock publishes
- an event Kafka never acknowledges stays pending and is sent later
- cleanup of published outbox rows and of expired processed event IDs (in batches, keeping recent ones), idempotent consumers, and separate migration histories

`OutboxWakeUpIT` sets the poll interval to one hour and checks that committed events are still sent within seconds: one event, several in one transaction, and a nested `REQUIRES_NEW` transaction that commits before its outer one.

`ResourceIdsTest` checks UUID parsing and the 404 for anything else.

`ServiceClientsTest` checks the registration id default and override, the startup failure for a missing registration, that services without a registration get no client beans, the bearer header, the token request, and the read timeouts of both (against a JDK HTTP server).

`KafkaRetryIT` runs Kafka alone: a listener that fails 15 times, more than spring-kafka's default ten attempts, still gets its record, the next record on the partition waits for it, and each attempt is logged with its cause. `KafkaRetryTest` checks the default schedule, the properties and the back-off rules without Docker.

`WorkQueueIT` runs RabbitMQ alone, with only the starter's settings: a sent item's properties, success on the third attempt, the dead-letter queue after three attempts or at once, a deleted queue, and an item no queue receives. `WorkAutoConfigurationTest` checks the beans and the retry setting without Docker.
