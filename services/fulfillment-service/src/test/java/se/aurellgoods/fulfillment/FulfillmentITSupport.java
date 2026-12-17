package se.aurellgoods.fulfillment;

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
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.web.client.RestClient;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Postgres, Kafka and RabbitMQ shared by both fulfillment ITs (started once, removed by Testcontainers when the JVM
 * ends), plus warehouse tokens and helpers for saga events, queues and the API.
 */
abstract class FulfillmentITSupport {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:19");

    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4-management");

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    static {
        POSTGRES.start();
        KAFKA.start();
        RABBIT.start();
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic("payment.captured", 1, (short) 1),
                    new NewTopic("fulfillment.packed", 1, (short) 1),
                    new NewTopic("fulfillment.shipped", 1, (short) 1))).all().get();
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

    @Autowired
    RabbitTemplate rabbit;

    @TestConfiguration
    static class TestTokens {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> switch (token) {
                case "wanda" -> jwt(token, "wanda-sub", "warehouse");
                case "walter" -> jwt(token, "walter-sub", "warehouse");
                case "admin" -> jwt(token, "admin-sub", "admin");
                case "anna" -> jwt(token, "anna-sub", "customer");
                default -> throw new BadJwtException("invalid token");
            };
        }

        private static Jwt jwt(String token, String sub, String role) {
            return Jwt.withTokenValue(token).header("alg", "RS256").subject(sub).issuedAt(Instant.now())
                    .expiresAt(Instant.now().plusSeconds(300)).claim("roles", List.of(role)).build();
        }
    }

    static void services(DynamicPropertyRegistry registry, FakeServices fakes) {
        registry.add("spring.security.oauth2.client.provider.identity.token-uri", () -> fakes.baseUrl() + "/token");
        registry.add("spring.security.oauth2.client.registration.fulfillment-service.client-secret", () -> "test-secret");
        registry.add("fulfillment.order-service-url", fakes::baseUrl);
        registry.add("fulfillment.catalog-graphql-url", () -> fakes.baseUrl() + "/graphql");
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

    static void paymentCaptured(UUID orderId, UUID eventId) {
        send("payment.captured", orderId.toString(), eventId, "{\"orderId\":\"" + orderId + "\",\"paymentId\":\""
                + UUID.randomUUID() + "\",\"amount\":{\"amount\":78200,\"currency\":\"SEK\"}}");
    }

    /** A JSON work item straight onto a queue, as another service would send it. */
    void sendWork(String queue, String messageId, String body) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(messageId);
        rabbit.send("", queue, new Message(body.getBytes(StandardCharsets.UTF_8), properties));
    }

    /** Takes messages off the queue until the one for this order arrives; others are dropped. */
    Message receive(String queue, String messageId) {
        Instant deadline = Instant.now().plus(TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            Message message = rabbit.receive(queue, 500);
            if (message != null && messageId.equals(message.getMessageProperties().getMessageId())) {
                return message;
            }
        }
        throw new AssertionError("Timed out waiting for " + messageId + " on " + queue);
    }

    String jobStatus(UUID orderId) {
        List<String> found = jdbc.queryForList("select status from pick_job where order_id = ?", String.class, orderId);
        return found.isEmpty() ? null : found.getFirst();
    }

    String jobId(UUID orderId) {
        return jdbc.queryForObject("select id::text from pick_job where order_id = ?", String.class, orderId);
    }

    void awaitJob(UUID orderId) {
        await(() -> jobStatus(orderId) != null, "pick job for " + orderId);
    }

    List<String> outbox(String topic, UUID orderId) {
        return jdbc.queryForList("select payload::text from platform.outbox where topic = ? and message_key = ? order by seq",
                String.class, topic, orderId.toString());
    }

    ResponseEntity<String> call(HttpMethod method, String path, String token) {
        RestClient.RequestBodySpec request = RestClient.builder().build().method(method)
                .uri("http://127.0.0.1:" + httpPort + path);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request.retrieve().onStatus(HttpStatusCode::isError, (req, res) -> { }).toEntity(String.class);
    }

    int status(HttpMethod method, String path, String token) {
        return call(method, path, token).getStatusCode().value();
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
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Timed out waiting for " + what);
    }
}
