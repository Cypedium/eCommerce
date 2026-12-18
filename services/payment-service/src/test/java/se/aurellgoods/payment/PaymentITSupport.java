package se.aurellgoods.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Supplier;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.client.RestClient;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.testsupport.Containers;

/**
 * Postgres and Kafka shared by both payment ITs (started once, removed by Testcontainers when the JVM ends), plus
 * shopper tokens and helpers for sending saga events and calling the API.
 */
abstract class PaymentITSupport {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = Containers.postgres();

    @ServiceConnection
    static final KafkaContainer KAFKA = Containers.kafka();

    static final String RETURN_URL = "http://localhost:3000/checkout/return";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    static {
        Containers.start(POSTGRES, KAFKA);
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic("order.placed", 1, (short) 1),
                    new NewTopic("inventory.stock-reserved", 1, (short) 1))).all().get();
        } catch (Exception e) {
            if (!(e.getCause() instanceof TopicExistsException)) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Value("${local.server.port}")
    int httpPort;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JsonMapper json;

    @TestConfiguration
    static class TestTokens {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> switch (token) {
                case "anna" -> jwt(token, "anna-sub", "customer");
                case "bertil" -> jwt(token, "bertil-sub", "customer");
                case "admin" -> jwt(token, "admin-sub", "admin");
                default -> throw new BadJwtException("invalid token");
            };
        }

        private static Jwt jwt(String token, String sub, String role) {
            return Jwt.withTokenValue(token).header("alg", "RS256").subject(sub).issuedAt(Instant.now())
                    .expiresAt(Instant.now().plusSeconds(300)).claim("roles", List.of(role)).build();
        }
    }

    /** order.placed as order-service sends it: a mug ×2 at 129 kr and a pan at 524 kr, 782 kr in total. */
    static String orderPlaced(UUID orderId, String customerId) {
        return orderPlaced(orderId, customerId, Instant.now());
    }

    static String orderPlaced(UUID orderId, String customerId, Instant placedAt) {
        return """
                {"orderId":"%s","number":"SO-100042","customerId":"%s","lines":[
                 {"productId":"prod-1","name":"Mug","quantity":2,"unitPrice":{"amount":12900,"currency":"SEK"}},
                 {"productId":"prod-2","name":"Pan","quantity":1,"unitPrice":{"amount":52400,"currency":"SEK"}}],
                 "total":{"amount":78200,"currency":"SEK"},"returnUrl":"%s?orderId=%s","placedAt":"%s"}"""
                .formatted(orderId, customerId, RETURN_URL, orderId, placedAt);
    }

    static void send(String topic, String key, UUID eventId, String payload) {
        Properties config = new Properties();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            ProducerRecord<String, String> record = new ProducerRecord<>(topic, key, payload);
            record.headers().add("event-id", eventId.toString().getBytes(StandardCharsets.UTF_8));
            producer.send(record).get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void placeOrder(UUID orderId, String customerId) {
        send("order.placed", orderId.toString(), UUID.randomUUID(), orderPlaced(orderId, customerId));
    }

    static void stockReserved(UUID orderId) {
        send("inventory.stock-reserved", orderId.toString(), UUID.randomUUID(),
                "{\"orderId\":\"" + orderId + "\",\"reservationId\":\"" + UUID.randomUUID()
                        + "\",\"lines\":[{\"productId\":\"prod-1\",\"quantity\":2}],\"expiresAt\":\"2026-12-17T10:15:00Z\"}");
    }

    String status(UUID orderId) {
        List<String> found = jdbc.queryForList("select status from payment where order_id = ?", String.class, orderId);
        return found.isEmpty() ? null : found.getFirst();
    }

    UUID paymentId(UUID orderId) {
        return jdbc.queryForObject("select id from payment where order_id = ?", UUID.class, orderId);
    }

    String sessionId(UUID orderId) {
        return jdbc.queryForObject("select provider_session_id from payment where order_id = ?", String.class, orderId);
    }

    List<String> outbox(String topic, UUID orderId) {
        return jdbc.queryForList("select payload::text from platform.outbox where topic = ? and message_key = ? order by seq",
                String.class, topic, orderId.toString());
    }

    void awaitStatus(UUID orderId, String expected) {
        await(() -> expected.equals(status(orderId)), "payment of " + orderId + " " + expected);
    }

    ResponseEntity<String> call(HttpMethod method, String path, String token) {
        RestClient.RequestBodySpec request = RestClient.builder().build().method(method)
                .uri("http://127.0.0.1:" + httpPort + path);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request.retrieve().onStatus(HttpStatusCode::isError, (req, res) -> { }).toEntity(String.class);
    }

    JsonNode body(ResponseEntity<String> response) {
        assertThat(response.getBody()).isNotNull();
        return json.readTree(response.getBody());
    }

    static void await(Supplier<Boolean> condition, String what) {
        Instant deadline = Instant.now().plus(TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            if (Boolean.TRUE.equals(condition.get())) {
                return;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Timed out waiting for " + what);
    }
}
