# test-support

Shared Testcontainers for the Java integration tests (`*IT`). Test scope only: no service ships it.

```xml
<dependency>
  <groupId>se.Aurellgoods</groupId>
  <artifactId>test-support</artifactId>
  <version>${project.version}</version>
  <scope>test</scope>
</dependency>
```

## What it does

`Containers` holds one Postgres 19, Kafka 4.4, RabbitMQ 4.4, Redis 8 and Mailpit (an SMTP server that keeps every email) per test JVM, the same versions as `docker-compose.yml`. Every integration test class in a module shares them, so a module starts each container once instead of once per class, and `Containers.start(...)` starts them in parallel. They are never stopped by the tests: Testcontainers' Ryuk removes them when the JVM exits.

```java
@DirtiesContext
@SpringBootTest
class OrderServiceIT {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = Containers.postgres();

    @ServiceConnection
    static final KafkaContainer KAFKA = Containers.kafka();

    static {
        Containers.start(POSTGRES, KAFKA);
    }
}
```

Rules for test classes that share containers:

- No `@Testcontainers` or `@Container`: they stop the containers after each class.
- Keep `@DirtiesContext`, so one class's listeners, relays and pools stop before the next class runs.
- Don't expect an empty broker or database: use your own topics, queues, keys and rows.

To change an image version, change it here and in `docker-compose.yml`.
