package se.aurellgoods.testsupport;

import java.util.Arrays;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startable;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * One container per kind and test JVM, shared by every integration test class in a module, with the versions from
 * docker-compose.yml. They are never stopped by the tests: Testcontainers' Ryuk removes them when the JVM exits.
 *
 * <p>Use them as static fields with {@code @ServiceConnection} (no {@code @Testcontainers} or {@code @Container},
 * which would stop them after each class) and start them together:
 *
 * <pre>{@code
 * @ServiceConnection
 * static final PostgreSQLContainer POSTGRES = Containers.postgres();
 * @ServiceConnection
 * static final KafkaContainer KAFKA = Containers.kafka();
 *
 * static {
 *     Containers.start(POSTGRES, KAFKA);
 * }
 * }</pre>
 *
 * <p>Test classes that share a container must not depend on it being empty: use their own topics, queues, keys or
 * rows.
 */
public final class Containers {

    public static final String POSTGRES_IMAGE = "postgres:19";
    public static final String KAFKA_IMAGE = "apache/kafka:4.4.0";
    public static final String RABBITMQ_IMAGE = "rabbitmq:4.4-management";
    public static final String REDIS_IMAGE = "redis:8";
    public static final int REDIS_PORT = 6379;
    public static final String MAILPIT_IMAGE = "axllent/mailpit:v1.35.1";
    public static final int MAILPIT_SMTP_PORT = 1025;
    public static final int MAILPIT_API_PORT = 8025;

    private static PostgreSQLContainer postgres;
    private static KafkaContainer kafka;
    private static RabbitMQContainer rabbit;
    private static GenericContainer<?> redis;
    private static GenericContainer<?> mailpit;

    private Containers() {
    }

    public static synchronized PostgreSQLContainer postgres() {
        if (postgres == null) {
            postgres = new PostgreSQLContainer(POSTGRES_IMAGE);
        }
        return postgres;
    }

    public static synchronized KafkaContainer kafka() {
        if (kafka == null) {
            kafka = new KafkaContainer(KAFKA_IMAGE);
        }
        return kafka;
    }

    public static synchronized RabbitMQContainer rabbit() {
        if (rabbit == null) {
            rabbit = new RabbitMQContainer(RABBITMQ_IMAGE);
        }
        return rabbit;
    }

    public static synchronized GenericContainer<?> redis() {
        if (redis == null) {
            redis = new GenericContainer<>(REDIS_IMAGE);
            redis.addExposedPort(REDIS_PORT);
        }
        return redis;
    }

    /** An SMTP server that keeps every email for its API to show. Its chaos API can make it refuse emails. */
    public static synchronized GenericContainer<?> mailpit() {
        if (mailpit == null) {
            mailpit = new GenericContainer<>(MAILPIT_IMAGE);
            mailpit.addExposedPorts(MAILPIT_SMTP_PORT, MAILPIT_API_PORT);
            mailpit.addEnv("MP_ENABLE_CHAOS", "true");
        }
        return mailpit;
    }

    /** Starts the containers in parallel and waits for all of them. Containers already running are left as they are. */
    public static void start(Startable... containers) {
        Startables.deepStart(Arrays.stream(containers)).join();
    }
}
