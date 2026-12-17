package se.aurellgoods.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import se.aurellgoods.platform.testapp.TestApplication;

/**
 * A listener that keeps failing gets its record again, past Spring Kafka's default ten attempts, and the records behind
 * it on the partition wait their turn. Each failed attempt is logged with its cause. Short intervals keep the test
 * fast; the defaults are checked in KafkaRetryTest.
 */
@Testcontainers
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
@Import(KafkaRetryIT.FlakyListener.class)
@SpringBootTest(classes = TestApplication.class, webEnvironment = WebEnvironment.NONE, properties = {
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
        "spring.kafka.consumer.auto-offset-reset=earliest",
        "platform.kafka.retry.initial-interval=10ms",
        "platform.kafka.retry.max-interval=50ms"
})
class KafkaRetryIT {

    @Container
    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    private static final String TOPIC = "platform.retry-test";
    private static final int FAILURES = 15;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private FlakyListener listener;

    @Test
    void retriesAFailingRecordUntilItSucceedsAndKeepsTheOrder(CapturedOutput output) throws Exception {
        kafka.send(TOPIC, "order-1", "first");
        kafka.send(TOPIC, "order-1", "second").get(10, TimeUnit.SECONDS);

        assertThat(listener.done.await(30, TimeUnit.SECONDS)).isTrue();
        assertThat(listener.attempts.get()).isEqualTo(FAILURES + 2);
        assertThat(listener.processed).containsExactly("first", "second");
        assertThat(output).contains("Kafka record " + TOPIC + "-0@0 (key order-1) failed attempt " + FAILURES
                + ", retrying with backoff: java.lang.IllegalStateException: dependency unavailable (test)");
    }

    @Configuration(proxyBeanMethods = false)
    static class FlakyListener {

        final AtomicInteger attempts = new AtomicInteger();
        final List<String> processed = new CopyOnWriteArrayList<>();
        final CountDownLatch done = new CountDownLatch(2);

        @Bean
        NewTopic retryTestTopic() {
            return new NewTopic(TOPIC, 1, (short) 1);
        }

        @KafkaListener(topics = TOPIC, groupId = "platform-retry-test")
        void on(String value) {
            if (attempts.incrementAndGet() <= FAILURES) {
                throw new IllegalStateException("dependency unavailable (test)");
            }
            processed.add(value);
            done.countDown();
        }
    }
}
