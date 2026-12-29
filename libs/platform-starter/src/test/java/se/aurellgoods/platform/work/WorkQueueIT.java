package se.aurellgoods.platform.work;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import se.aurellgoods.platform.testapp.TestApplication;
import se.aurellgoods.testsupport.Containers;

/** Work items against a real RabbitMQ, with only the starter's own settings: retries, dead letters and lost queues. */
@DirtiesContext
@Import(WorkQueueIT.Worker.class)
@SpringBootTest(classes = TestApplication.class, webEnvironment = WebEnvironment.NONE, properties = {
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration,"
                + "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration",
        "platform.work.retry-delays=100ms,200ms"
})
class WorkQueueIT {

    @ServiceConnection
    static final RabbitMQContainer RABBIT = Containers.rabbit();

    static {
        Containers.start(RABBIT);
    }

    private static final String QUEUE = "platform.work-test";
    private static final String SEND_ONLY = "platform.work-test-out";
    private static final long TIMEOUT_MS = 10_000;

    @Autowired
    private WorkPublisher publisher;

    @Autowired
    private RabbitTemplate rabbit;

    @Autowired
    private AmqpAdmin admin;

    @Autowired
    private Worker worker;

    @Test
    void sendsPersistentJsonWithItsIdAndReplyQueue() {
        publisher.send(SEND_ONLY, "sent", Map.of("orderId", "sent"), "platform.replies");

        Message message = rabbit.receive(SEND_ONLY, TIMEOUT_MS);

        assertThat(message).isNotNull();
        assertThat(new String(message.getBody(), StandardCharsets.UTF_8)).isEqualTo("{\"orderId\":\"sent\"}");
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo("sent");
        assertThat(message.getMessageProperties().getReplyTo()).isEqualTo("platform.replies");
        assertThat(message.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(message.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
    }

    @Test
    void retriesUntilTheThirdAttempt() throws Exception {
        worker.failures.put("recovers", 2);

        publisher.send(QUEUE, "recovers", Map.of(), null);

        assertThat(worker.done.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS)).isEqualTo("recovers");
        assertThat(worker.attempts("recovers")).isEqualTo(3);
    }

    @Test
    void movesTheItemToTheDeadLetterQueueAfterThreeAttempts() {
        worker.failures.put("stays-down", 100);

        publisher.send(QUEUE, "stays-down", Map.of("orderId", "stays-down"), null);
        Message dead = deadLetter("stays-down");

        assertThat(worker.attempts("stays-down")).isEqualTo(3);
        assertThat(dead.getMessageProperties().<String>getHeader("x-failure")).isEqualTo("IllegalStateException");
        assertThat(dead.getMessageProperties().getHeaders()).as("gets all its attempts if moved back")
                .doesNotContainKey("x-attempt");
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).contains("stays-down");
    }

    @Test
    void doesNotRetryAnItemThatCanNeverSucceed() {
        publisher.send(QUEUE, "impossible", Map.of(), null);

        assertThat(deadLetter("impossible").getMessageProperties().<String>getHeader("x-failure"))
                .isEqualTo("PermanentFailure");
        assertThat(worker.attempts("impossible")).isEqualTo(1);
    }

    @Test
    void declaresADeletedQueueAgainAndSendsTheItem() {
        admin.deleteQueue(SEND_ONLY + ".deleted");

        publisher.send(SEND_ONLY + ".deleted", "again", Map.of(), null);

        assertThat(rabbit.receive(SEND_ONLY + ".deleted", TIMEOUT_MS)).isNotNull();
    }

    @Test
    void failsWhenNoQueueReceivesTheItem() {
        assertThatThrownBy(() -> publisher.send("no.such.queue", "lost", Map.of(), null))
                .isInstanceOf(AmqpException.class).hasMessageContaining("no.such.queue");
    }

    private Message deadLetter(String messageId) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
        while (System.nanoTime() < deadline) {
            Message message = rabbit.receive(QUEUE + ".dlq", 500);
            if (message != null && messageId.equals(message.getMessageProperties().getMessageId())) {
                return message;
            }
        }
        throw new AssertionError(messageId + " was not dead-lettered");
    }

    /** Fails each message ID as often as the test asks for; "impossible" can never succeed. */
    @Configuration(proxyBeanMethods = false)
    static class Worker {

        final Map<String, Integer> failures = new ConcurrentHashMap<>();
        final BlockingQueue<String> done = new LinkedBlockingQueue<>();
        private final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();

        @Autowired
        private WorkRunner runner;

        @Bean
        Declarables testQueues(WorkTopology topology) {
            var declarables = topology.consumedQueue(QUEUE);
            declarables.add(WorkTopology.workQueue(SEND_ONLY));
            declarables.add(WorkTopology.workQueue(SEND_ONLY + ".deleted"));
            return new Declarables(declarables);
        }

        int attempts(String messageId) {
            return attempts.get(messageId).get();
        }

        @RabbitListener(queues = QUEUE)
        void on(Message message) {
            runner.run(message, this::work);
        }

        private void work(Message message) {
            String id = message.getMessageProperties().getMessageId();
            int attempt = attempts.computeIfAbsent(id, key -> new AtomicInteger()).incrementAndGet();
            if (id.equals("impossible")) {
                throw new PermanentFailure("impossible (test)");
            }
            if (attempt <= failures.getOrDefault(id, 0)) {
                throw new IllegalStateException("dependency unavailable (test)");
            }
            done.add(id);
        }
    }
}
