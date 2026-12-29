package se.aurellgoods.integration;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.testsupport.Containers;

/** Real Postgres and RabbitMQ, and the label queues as fulfillment-service uses them. */
abstract class IntegrationITSupport {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = Containers.postgres();

    @ServiceConnection
    static final RabbitMQContainer RABBIT = Containers.rabbit();

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    static {
        Containers.start(POSTGRES, RABBIT);
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RabbitTemplate rabbit;

    @Autowired
    JsonMapper json;

    @TestConfiguration
    static class NoTokens {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new BadJwtException("invalid token");
            };
        }
    }

    static String request(UUID orderId) {
        return """
                {"orderId":"%s","orderNumber":"SO-1","carrier":"PostNord","shipTo":{"fullName":"Åsa Andersson",
                "street":"Storgatan 1","postalCode":"111 22","city":"Stockholm","country":"SE","email":"asa@example.test"},
                "lines":[{"sku":"MUG-1","name":"Mug","quantity":2}]}""".formatted(orderId);
    }

    void send(UUID orderId) {
        send(orderId.toString(), request(orderId), "label.result");
    }

    void send(String messageId, String body, String replyTo) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(messageId);
        properties.setReplyTo(replyTo);
        rabbit.send("", "label.request", new Message(body.getBytes(StandardCharsets.UTF_8), properties));
    }

    JsonNode result(UUID orderId) {
        Message message = receive("label.result", orderId.toString());
        return json.readTree(message.getBody());
    }

    /** The exception that sent this message to the dead-letter queue. */
    String deadLetter(Object messageId) {
        return receive("label.request.dlq", messageId.toString()).getMessageProperties().getHeader("x-failure");
    }

    /** Drops messages of other tests on the way: they have been checked. */
    Message receive(String queue, String messageId) {
        return await(() -> {
            Message message = rabbit.receive(queue, 500);
            return message != null && messageId.equals(message.getMessageProperties().getMessageId()) ? message : null;
        }, messageId + " on " + queue);
    }

    List<String> status(UUID orderId) {
        return jdbc.queryForList("select status from label_booking where order_id = ?", String.class, orderId);
    }

    static <T> T await(Supplier<T> supplier, String what) {
        Instant deadline = Instant.now().plus(TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            T found = supplier.get();
            if (found != null) {
                return found;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Timed out waiting for " + what);
    }
}
