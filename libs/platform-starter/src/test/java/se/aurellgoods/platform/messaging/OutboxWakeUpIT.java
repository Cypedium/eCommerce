package se.aurellgoods.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import se.aurellgoods.platform.testapp.TestApplication;

/**
 * The relay's wake-up after commit. The poll interval is one hour, so an event that is published within seconds can
 * only have been sent because its transaction's commit woke the relay.
 */
@Testcontainers
@DirtiesContext
@SpringBootTest(classes = TestApplication.class, webEnvironment = WebEnvironment.NONE, properties = {
        "spring.autoconfigure.exclude=",
        "platform.outbox.poll-interval=1h"
})
class OutboxWakeUpIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:19");

    @Container
    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    private static final Duration WAKE_UP_TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    private Outbox outbox;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void commitSendsTheEventWithoutWaitingForThePoll() {
        UUID eventId = transaction.execute(status -> outbox.publish(topic(), "order-1", "Placed", Map.of("n", 1)));

        assertThat(awaitPublished(eventId)).as("sent after the commit, not after the 1 h poll").isTrue();
    }

    @Test
    void everyEventOfOneTransactionIsSent() {
        String topic = topic();
        List<UUID> ids = transaction.execute(status -> List.of(
                outbox.publish(topic, "order-2", "Step", Map.of("step", "a")),
                outbox.publish(topic, "order-2", "Step", Map.of("step", "b")),
                outbox.publish(topic, "order-2", "Step", Map.of("step", "c"))));

        for (UUID id : ids) {
            assertThat(awaitPublished(id)).as(id.toString()).isTrue();
        }
    }

    @Test
    void nestedTransactionWakesTheRelayWhenItCommits() {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        Boolean sentWhileOuterOpen = transaction.execute(outer -> {
            outbox.publish(topic(), "order-3", "Outer", Map.of("outer", true));
            UUID inner = requiresNew.execute(status -> outbox.publish(topic(), "order-4", "Inner", Map.of("inner", true)));
            return awaitPublished(inner);
        });

        assertThat(sentWhileOuterOpen).as("the inner commit woke the relay before the outer one finished").isTrue();
    }

    private boolean awaitPublished(UUID eventId) {
        Instant deadline = Instant.now().plus(WAKE_UP_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            List<Timestamp> publishedAt = jdbc.queryForList(
                    "select published_at from platform.outbox where id = ?", Timestamp.class, eventId);
            if (!publishedAt.isEmpty() && publishedAt.getFirst() != null) {
                return true;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static String topic() {
        return "test.wakeup." + UUID.randomUUID();
    }
}
