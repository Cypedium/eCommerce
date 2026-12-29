package se.aurellgoods.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatusCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;

import se.aurellgoods.notification.email.DeliveryLog;
import se.aurellgoods.notification.email.EmailType;
import se.aurellgoods.testsupport.Containers;

/**
 * The whole service against real Postgres, Kafka, RabbitMQ and an SMTP server (Mailpit): from the saga event to the
 * email that arrives. order-service and the token endpoint are {@link FakeServices}.
 */
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "platform.work.retry-delays=200ms,400ms",
        "notification.storefront-url=https://shop.example"
})
class NotificationServiceIT {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = Containers.postgres();

    @ServiceConnection
    static final KafkaContainer KAFKA = Containers.kafka();

    @ServiceConnection
    static final RabbitMQContainer RABBIT = Containers.rabbit();

    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final FakeServices FAKES;
    private static final Mailpit MAILPIT;

    static {
        Containers.start(POSTGRES, KAFKA, RABBIT, Containers.mailpit());
        MAILPIT = new Mailpit();
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            FAKES = new FakeServices();
            // One partition: once a later event is handled, the earlier ones were too.
            admin.createTopics(List.of(new NewTopic("payment.captured", 1, (short) 1),
                    new NewTopic("fulfillment.shipped", 1, (short) 1))).all().get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RabbitTemplate rabbit;

    @Autowired
    private DeliveryLog deliveries;

    @Value("${local.server.port}")
    private int port;

    @Value("${local.management.port}")
    private int managementPort;

    @TestConfiguration
    static class NoTokens {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new BadJwtException("invalid token");
            };
        }
    }

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.client.provider.identity.token-uri", () -> FAKES.baseUrl() + "/token");
        registry.add("spring.security.oauth2.client.registration.notification-service.client-secret", () -> "test-secret");
        registry.add("notification.order-service-url", FAKES::baseUrl);
        registry.add("spring.mail.host", () -> Containers.mailpit().getHost());
        registry.add("spring.mail.port", () -> Containers.mailpit().getMappedPort(Containers.MAILPIT_SMTP_PORT));
    }

    @AfterEach
    void healMailServer() {
        MAILPIT.acceptRecipients();
    }

    @AfterAll
    static void stopFakes() throws IOException {
        FAKES.stop();
    }

    // ---- the two emails ----

    @Test
    void aPaidOrderIsConfirmedOnce() {
        UUID orderId = order("SO-300001", "PAYMENT_CAPTURED", "confirmed@example.test");
        captured(orderId);
        JsonNode email = awaitEmail("confirmed@example.test");

        assertThat(email.path("Subject").asString()).isEqualTo("Your order SO-300001 is confirmed");
        assertThat(email.path("From").path("Address").asString()).isEqualTo("orders@aurellgoods.example");
        assertThat(email.path("From").path("Name").asString()).isEqualTo("Aurell Goods");
        assertThat(email.path("To").size()).as("the account's address only").isEqualTo(1);
        String orderUrl = "https://shop.example/orders/" + orderId;
        for (String part : List.of(email.path("HTML").asString(), email.path("Text").asString())) {
            assertThat(spaces(part)).contains("SO-300001", "2 × Mug", "259,00 kr", "1 × Pan", "1 358,00 kr", "Anna Andersson",
                    "Storgatan 1", "111 22 Stockholm", orderUrl).doesNotContain("${", "[[", "[(", " th:");
        }

        captured(orderId); // the same fact as a new event, for example replayed from Kafka
        UUID marker = order("SO-300002", "PAYMENT_CAPTURED", "confirmed-marker@example.test");
        captured(marker);
        awaitEmail("confirmed-marker@example.test");
        assertThat(FAKES.orderCalls(orderId.toString())).as("the duplicate was handled").isEqualTo(2);
        assertThat(MAILPIT.to("confirmed@example.test")).hasSize(1);
        awaitLogged(orderId, "ORDER_CONFIRMED");
    }

    @Test
    void aShippedOrderIsAnnouncedWithItsTracking() {
        UUID orderId = order("SO-300003", "SHIPPED", "shipped@example.test");
        shipped(orderId, "https://tracking.example/PN1");
        JsonNode email = awaitEmail("shipped@example.test");

        assertThat(email.path("Subject").asString()).isEqualTo("Your order SO-300003 has shipped");
        assertThat(email.path("HTML").asString()).contains("PostNord", "PN123456789SE", "href=\"https://tracking.example/PN1\"");
        assertThat(email.path("Text").asString()).contains("has shipped with PostNord.", "Tracking number: PN123456789SE",
                "Track your parcel: https://tracking.example/PN1").doesNotContain("[/]", "[#");
        awaitLogged(orderId, "ORDER_SHIPPED");
    }

    @Test
    void aLinkThatIsNotHttpsIsLeftOut() {
        UUID orderId = order("SO-300004", "SHIPPED", "unsafe-link@example.test");
        shipped(orderId, "javascript:alert(1)");
        JsonNode email = awaitEmail("unsafe-link@example.test");

        assertThat(email.path("HTML").asString()).contains("PN123456789SE").doesNotContain("javascript:", "Track your parcel");
        assertThat(email.path("Text").asString()).doesNotContain("javascript:", "Track your parcel");
    }

    @Test
    void textFromTheOrderCannotBecomeHtml() {
        UUID orderId = UUID.randomUUID();
        FAKES.order(orderId.toString(), "SO-300005", "PAYMENT_CAPTURED", "Åsa <script>alert(1)</script> & Bo",
                "escaped@example.test", "Mug <b>\"XL\"</b>");
        captured(orderId);
        JsonNode email = awaitEmail("escaped@example.test");

        assertThat(email.path("HTML").asString()).contains("Åsa &lt;script&gt;", "&amp; Bo", "Mug &lt;b&gt;")
                .doesNotContain("<script>", "<b>");
        assertThat(email.path("Text").asString()).contains("Åsa <script>alert(1)</script> & Bo", "Mug <b>\"XL\"</b>");
    }

    // ---- failures ----

    @Test
    void anOrderServiceOutageIsRetried() {
        UUID orderId = order("SO-300006", "PAYMENT_CAPTURED", "outage@example.test");
        FAKES.failOrder(orderId.toString(), 2);
        captured(orderId);

        awaitEmail("outage@example.test");
        assertThat(FAKES.orderCalls(orderId.toString())).as("third attempt").isEqualTo(3);
    }

    @Test
    void anEmailTheMailServerCannotTakeNowWaitsInTheDeadLetterQueueAndCanBeSentLater(CapturedOutput output) {
        MAILPIT.refuseRecipients(451);
        UUID orderId = order("SO-300007", "PAYMENT_CAPTURED", "later@example.test");
        captured(orderId);
        Message dead = deadLetter(orderId.toString());

        assertThat(failure(dead)).isEqualTo("MailSendException");
        assertThat(FAKES.orderCalls(orderId.toString())).as("three attempts").isEqualTo(3);
        assertThat(sent(orderId)).as("a failed email is not logged as sent").isEmpty();
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8) + dead.getMessageProperties())
                .doesNotContain("later@example.test", "Anna");

        assertThat(output).contains(orderId.toString()).doesNotContain("later@example.test");

        MAILPIT.acceptRecipients();
        rabbit.send("", "notify.email", dead);
        awaitEmail("later@example.test");
        awaitLogged(orderId, "ORDER_CONFIRMED");
    }

    @Test
    void anAddressRefusedForGoodIsNotRetried(CapturedOutput output) {
        MAILPIT.refuseRecipients(550);
        UUID orderId = order("SO-300008", "PAYMENT_CAPTURED", "no-such-box@example.test");
        captured(orderId);

        assertThat(failure(deadLetter(orderId.toString()))).isEqualTo("PermanentFailure");
        assertThat(FAKES.orderCalls(orderId.toString())).isEqualTo(1);
        assertThat(sent(orderId)).isEmpty();
        assertThat(output).contains(orderId.toString()).doesNotContain("no-such-box@example.test");
    }

    @Test
    void malformedWorkAndUnknownOrdersAreDeadLetteredAtOnce() {
        UUID unknown = UUID.randomUUID();
        sendWork(unknown.toString(), "{\"orderId\":\"" + unknown + "\",\"type\":\"ORDER_CONFIRMED\"}");
        assertThat(failure(deadLetter(unknown.toString()))).isEqualTo("PermanentFailure");
        assertThat(FAKES.orderCalls(unknown.toString())).isEqualTo(1);

        Map.of("junk-1", "not json",
                "junk-2", "{\"orderId\":\"" + unknown + "\",\"type\":\"BIRTHDAY\"}",
                "junk-3", "{\"orderId\":\"" + unknown + "\"}",
                "junk-4", "{\"orderId\":\"" + unknown + "\",\"type\":\"ORDER_SHIPPED\"}").forEach((id, body) -> {
                    sendWork(id, body);
                    assertThat(failure(deadLetter(id))).as(body).isEqualTo("PermanentFailure");
                });
    }

    @Test
    void cancelledOrdersOldEventsAndMalformedEventsSendNothing() {
        UUID cancelled = order("SO-300009", "CANCELLED", "cancelled@example.test");
        captured(cancelled);
        UUID old = order("SO-300010", "PAYMENT_CAPTURED", "old@example.test");
        send("payment.captured", "{\"orderId\":\"" + old + "\"}", Instant.now().minus(Duration.ofHours(25)));
        send("payment.captured", "not json", Instant.now());
        send("payment.captured", "{\"orderId\":\"not-a-uuid\"}", Instant.now());
        UUID marker = order("SO-300011", "PAYMENT_CAPTURED", "nothing-marker@example.test");
        captured(marker);
        awaitEmail("nothing-marker@example.test");

        assertThat(FAKES.orderCalls(cancelled.toString())).isEqualTo(1);
        assertThat(FAKES.orderCalls(old.toString())).isZero();
        assertThat(MAILPIT.to("cancelled@example.test")).isEmpty();
        assertThat(sent(cancelled)).isEmpty();

        UUID noTracking = order("SO-300012", "SHIPPED", "no-tracking@example.test");
        send("fulfillment.shipped", "{\"orderId\":\"" + noTracking + "\"}", Instant.now());
        UUID shippedMarker = order("SO-300013", "SHIPPED", "shipped-marker@example.test");
        shipped(shippedMarker, null);
        awaitEmail("shipped-marker@example.test");
        assertThat(FAKES.orderCalls(noTracking.toString())).isZero();
    }

    // ---- the delivery log ----

    @Test
    void workersWithTheSameEmailSendItOnce() {
        UUID orderId = UUID.randomUUID();
        AtomicInteger sends = new AtomicInteger();

        List<CompletableFuture<Boolean>> workers = IntStream.range(0, 5).mapToObj(i -> CompletableFuture.supplyAsync(
                () -> deliveries.sendOnce(orderId, EmailType.ORDER_CONFIRMED, sends::incrementAndGet))).toList();

        assertThat(workers.stream().map(CompletableFuture::join)).containsOnlyOnce(true);
        assertThat(sends).hasValue(1);
        assertThat(deliveries.sendOnce(orderId, EmailType.ORDER_SHIPPED, sends::incrementAndGet)).as("another email").isTrue();
    }

    @Test
    void aFailedSendIsNotLogged() {
        UUID orderId = UUID.randomUUID();

        assertThatThrownBy(() -> deliveries.sendOnce(orderId, EmailType.ORDER_CONFIRMED, () -> {
            throw new IllegalStateException("mail server down (test)");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(sent(orderId)).isEmpty();
    }

    // ---- HTTP ----

    @Test
    void onlyHealthProbesAnswerWithoutAToken() {
        assertThat(get(port, "/")).isEqualTo(401);
        assertThat(get(managementPort, "/actuator/health/readiness")).isEqualTo(200);
    }

    // ---- helpers ----

    private static UUID order(String number, String status, String email) {
        UUID orderId = UUID.randomUUID();
        FAKES.order(orderId.toString(), number, status, "Anna Andersson", email, "Mug");
        return orderId;
    }

    private static void captured(UUID orderId) {
        send("payment.captured", "{\"orderId\":\"" + orderId + "\",\"paymentId\":\"" + UUID.randomUUID()
                + "\",\"amount\":{\"amount\":135800,\"currency\":\"SEK\"}}", Instant.now());
    }

    private static void shipped(UUID orderId, String trackingUrl) {
        send("fulfillment.shipped", "{\"orderId\":\"" + orderId + "\",\"trackingNumber\":\"PN123456789SE\",\"carrier\":\"PostNord\""
                + (trackingUrl == null ? "" : ",\"trackingUrl\":\"" + trackingUrl + "\"") + "}", Instant.now());
    }

    private static void send(String topic, String payload, Instant occurredAt) {
        Properties config = new Properties();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            ProducerRecord<String, String> record = new ProducerRecord<>(topic, "key", payload);
            record.headers().add("event-id", UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8))
                    .add("occurred-at", occurredAt.toString().getBytes(StandardCharsets.UTF_8));
            producer.send(record).get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void sendWork(String messageId, String body) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(messageId);
        rabbit.send("", "notify.email", new Message(body.getBytes(StandardCharsets.UTF_8), properties));
    }

    private Message deadLetter(String messageId) {
        return await(() -> {
            Message message = rabbit.receive("notify.email.dlq", 500);
            return message != null && messageId.equals(message.getMessageProperties().getMessageId()) ? message : null;
        }, messageId + " in the dead-letter queue");
    }

    private static String failure(Message dead) {
        return dead.getMessageProperties().getHeader("x-failure");
    }

    private List<String> sent(UUID orderId) {
        return jdbc.queryForList("select type from email_delivery where order_id = ?", String.class, orderId);
    }

    /** The entry is committed just after the mail server has accepted the email. */
    private void awaitLogged(UUID orderId, String type) {
        await(() -> sent(orderId).equals(List.of(type)) ? true : null, type + " in the delivery log");
    }

    private JsonNode awaitEmail(String address) {
        return await(() -> MAILPIT.to(address).stream().findFirst().orElse(null), "an email to " + address);
    }

    /** Prices use no-break spaces. */
    private static String spaces(String text) {
        return text.replace("&nbsp;", " ").replace('\u00a0', ' ').replace('\u202f', ' ');
    }

    private static int get(int port, String path) {
        return RestClient.create("http://127.0.0.1:" + port).get().uri(path).retrieve()
                .onStatus(HttpStatusCode::isError, (request, response) -> { }).toBodilessEntity().getStatusCode().value();
    }

    /** Polls until the supplier returns something. */
    private static <T> T await(Supplier<T> supplier, String what) {
        Instant deadline = Instant.now().plus(TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            T found = supplier.get();
            if (found != null) {
                return found;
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
