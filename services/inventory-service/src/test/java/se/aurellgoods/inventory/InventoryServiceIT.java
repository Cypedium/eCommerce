package se.aurellgoods.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.grpc.server.lifecycle.GrpcServerStartedEvent;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import se.aurellgoods.contracts.inventory.v1.InventoryServiceGrpc;
import se.aurellgoods.contracts.inventory.v1.ReleaseStockRequest;
import se.aurellgoods.contracts.inventory.v1.ReserveStockRequest;
import se.aurellgoods.contracts.inventory.v1.ReserveStockResponse;
import se.aurellgoods.contracts.inventory.v1.StockLine;
import se.aurellgoods.inventory.reservation.ReservationExpiryJob;
import se.aurellgoods.testsupport.Containers;

/**
 * The whole service against real Postgres and Kafka: gRPC over a real channel with order-service, customer and
 * storefront tokens, the admin REST API, saga events in the outbox, payment events from Kafka, and expiry.
 */
@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "spring.grpc.server.port=0",
        "management.server.port=0",
        "inventory.expiry-interval=1h",
        "platform.outbox.poll-interval=100ms"
})
class InventoryServiceIT {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = Containers.postgres();

    @ServiceConnection
    static final KafkaContainer KAFKA = Containers.kafka();

    static {
        Containers.start(POSTGRES, KAFKA);
    }

    private static final AtomicInteger GRPC_PORT = new AtomicInteger();
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private static ManagedChannel channel;

    @Value("${local.server.port}")
    private int httpPort;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ReservationExpiryJob expiryJob;

    @Autowired
    private TransactionTemplate transaction;

    /** Stand-in for Keycloak; the platform-starter's real converter maps scopes and roles. */
    @TestConfiguration
    static class TestSupport {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> switch (token) {
                case "order-service" -> jwt(token, "service-account-order-service", List.of(), "inventory.reserve");
                case "storefront" -> jwt(token, "service-account-storefront-web", List.of(), "catalog.read");
                case "customer" -> jwt(token, "anna", List.of("customer"), null);
                case "admin" -> jwt(token, "admin-1", List.of("admin"), null);
                default -> throw new BadJwtException("invalid token");
            };
        }

        @Bean
        ApplicationListener<GrpcServerStartedEvent> grpcPort() {
            return event -> GRPC_PORT.set(event.getPort());
        }

        private static Jwt jwt(String token, String sub, List<String> roles, String scope) {
            Jwt.Builder builder = Jwt.withTokenValue(token).header("alg", "RS256").subject(sub)
                    .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).claim("roles", roles);
            return scope == null ? builder.build() : builder.claim("scope", scope).build();
        }
    }

    @BeforeAll
    static void createTopics() throws Exception {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic("payment.authorized", 1, (short) 1),
                    new NewTopic("payment.captured", 1, (short) 1),
                    new NewTopic("payment.failed", 1, (short) 1))).all().get();
        }
    }

    @AfterAll
    static void closeChannel() {
        if (channel != null) {
            channel.shutdownNow();
        }
    }

    // ---- gRPC security ----

    @Test
    void grpcWithoutTokenIsUnauthenticated() {
        assertThatThrownBy(() -> grpc(null).reserveStock(reserve(orderId(), line("p", 1))))
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED));
    }

    @Test
    void grpcWithoutReserveScopeIsPermissionDenied() {
        for (String token : List.of("customer", "admin", "storefront")) {
            assertThatThrownBy(() -> grpc(token).reserveStock(reserve(orderId(), line("p", 1))))
                    .as(token)
                    .isInstanceOfSatisfying(StatusRuntimeException.class,
                            e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        }
    }

    @Test
    void malformedRequestIsInvalidArgument() {
        for (ReserveStockRequest bad : List.of(
                reserve("", line("p", 1)),
                ReserveStockRequest.newBuilder().setOrderId(orderId()).build(),
                reserve(orderId(), line("p", 0)),
                reserve(orderId(), line("p", 1000)),
                reserve(orderId(), line("", 1)))) {
            assertThatThrownBy(() -> grpc("order-service").reserveStock(bad))
                    .isInstanceOfSatisfying(StatusRuntimeException.class,
                            e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
        }
    }

    // ---- reserve and release ----

    @Test
    void reservesAllLinesAndEmitsEvents() {
        String a = product(10);
        String b = product(5);
        String order = orderId();

        ReserveStockResponse response = grpc("order-service").reserveStock(reserve(order, line(a, 3), line(b, 1), line(a, 1)));

        assertThat(response.getResult()).isEqualTo(ReserveStockResponse.Result.RESERVED);
        assertThat(response.getReservationId()).isNotBlank();
        assertThat(Instant.ofEpochSecond(response.getExpiresAt().getSeconds()))
                .isBetween(Instant.now().plus(Duration.ofMinutes(14)), Instant.now().plus(Duration.ofMinutes(16)));
        assertThat(stock(a)).containsExactly(10, 4);
        assertThat(stock(b)).containsExactly(5, 1);

        assertThat(outbox("inventory.stock-reserved", order)).singleElement().satisfies(payload ->
                assertThat(payload).contains("\"orderId\":\"" + order + "\"", "\"quantity\":4", response.getReservationId()));
        assertThat(outbox("inventory.stock-changed", a)).last().satisfies(p -> assertThat(p).contains("\"available\":6"));
        assertThat(outbox("inventory.stock-changed", b)).last().satisfies(p -> assertThat(p).contains("\"available\":4"));
    }

    @Test
    void reserveIsIdempotentByOrderId() {
        String a = product(10);
        String order = orderId();

        ReserveStockResponse first = grpc("order-service").reserveStock(reserve(order, line(a, 2)));
        ReserveStockResponse retry = grpc("order-service").reserveStock(reserve(order, line(a, 2)));

        assertThat(retry.getReservationId()).isEqualTo(first.getReservationId());
        assertThat(stock(a)).as("reserved once").containsExactly(10, 2);
        assertThat(outbox("inventory.stock-reserved", order)).hasSize(1);
    }

    @Test
    void aRetryRenewsAnActiveReservation() {
        String a = product(10);
        String order = orderId();
        grpc("order-service").reserveStock(reserve(order, line(a, 2)));
        jdbc.update("update reservation set expires_at = now() + interval '1 minute' where order_id = ?", order);

        ReserveStockResponse retry = grpc("order-service").reserveStock(reserve(order, line(a, 2)));

        assertThat(Instant.ofEpochSecond(retry.getExpiresAt().getSeconds())).isAfter(Instant.now().plus(Duration.ofMinutes(14)));
        assertThat(jdbc.queryForObject("select expires_at > now() + interval '14 minutes' from reservation where order_id = ?",
                Boolean.class, order)).isTrue();
        assertThat(stock(a)).as("reserved once").containsExactly(10, 2);
    }

    @Test
    void aRetryIsRefusedOnceTheReservationHasEnded() {
        String a = product(10);
        String expired = orderId();
        String released = orderId();
        grpc("order-service").reserveStock(reserve(expired, line(a, 2)));
        grpc("order-service").reserveStock(reserve(released, line(a, 3)));
        jdbc.update("update reservation set expires_at = now() - interval '1 minute' where order_id = ?", expired);
        expiryJob.releaseExpired();
        grpc("order-service").releaseStock(release(released));

        for (ReserveStockRequest retry : List.of(reserve(expired, line(a, 2)), reserve(released, line(a, 3)))) {
            assertRefused(retry);
        }

        assertThat(stock(a)).containsExactly(10, 0);
    }

    @Test
    void aRetryWithOtherLinesIsRefused() {
        String a = product(10);
        String b = product(10);
        String reserved = orderId();
        String failed = orderId();
        grpc("order-service").reserveStock(reserve(reserved, line(a, 1)));
        grpc("order-service").reserveStock(reserve(failed, line(b, 11)));

        for (ReserveStockRequest retry : List.of(reserve(reserved, line(a, 5)), reserve(reserved, line(b, 1)),
                reserve(reserved, line(a, 1), line(b, 1)), reserve(failed, line(b, 1)))) {
            assertRefused(retry);
        }

        assertThat(stock(a)).as("the first reservation is untouched").containsExactly(10, 1);
        assertThat(stock(b)).containsExactly(10, 0);
    }

    private void assertRefused(ReserveStockRequest request) {
        assertThatThrownBy(() -> grpc("order-service").reserveStock(request))
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION));
    }

    @Test
    void insufficientStockReservesNothingAndIsRemembered() {
        String a = product(10);
        String b = product(1);
        String order = orderId();

        ReserveStockResponse response = grpc("order-service")
                .reserveStock(reserve(order, line(a, 2), line(b, 3), line("never-stocked", 1)));

        assertThat(response.getResult()).isEqualTo(ReserveStockResponse.Result.INSUFFICIENT_STOCK);
        assertThat(response.getShortagesList()).extracting(s -> s.getProductId() + ":" + s.getRequested() + "/" + s.getAvailable())
                .containsExactlyInAnyOrder(b + ":3/1", "never-stocked:1/0");
        assertThat(stock(a)).as("all or nothing").containsExactly(10, 0);
        assertThat(outbox("inventory.reservation-failed", order)).singleElement()
                .satisfies(p -> assertThat(p).contains("INSUFFICIENT_STOCK", b));

        setStock(b, 50);
        assertThat(grpc("order-service").reserveStock(reserve(order, line(a, 2), line(b, 3), line("never-stocked", 1))).getResult())
                .as("a retry returns the first answer").isEqualTo(ReserveStockResponse.Result.INSUFFICIENT_STOCK);
    }

    @Test
    void lastUnitGoesToExactlyOneOfManyConcurrentShoppers() throws Exception {
        String last = product(1);
        int shoppers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(shoppers);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ReserveStockResponse.Result>> results = new ArrayList<>();
            for (int i = 0; i < shoppers; i++) {
                Callable<ReserveStockResponse.Result> shopper = () -> {
                    start.await();
                    return grpc("order-service").reserveStock(reserve(orderId(), line(last, 1))).getResult();
                };
                results.add(pool.submit(shopper));
            }
            start.countDown();
            List<ReserveStockResponse.Result> outcomes = new ArrayList<>();
            for (Future<ReserveStockResponse.Result> result : results) {
                outcomes.add(result.get());
            }
            assertThat(outcomes).filteredOn(r -> r == ReserveStockResponse.Result.RESERVED).hasSize(1);
            assertThat(outcomes).filteredOn(r -> r == ReserveStockResponse.Result.INSUFFICIENT_STOCK).hasSize(shoppers - 1);
            assertThat(stock(last)).containsExactly(1, 1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void releaseFreesStockOnce() {
        String a = product(4);
        String order = orderId();
        grpc("order-service").reserveStock(reserve(order, line(a, 3)));

        assertThat(grpc("order-service").releaseStock(release(order)).getReleased()).isTrue();
        assertThat(grpc("order-service").releaseStock(release(order)).getReleased()).isFalse();
        assertThat(grpc("order-service").releaseStock(release("unknown-" + order)).getReleased()).isFalse();

        assertThat(stock(a)).containsExactly(4, 0);
        assertThat(status(order)).isEqualTo("RELEASED");
        assertThat(outbox("inventory.stock-changed", a)).last().satisfies(p -> assertThat(p).contains("\"available\":4"));
    }

    /** catalog-service keeps the level with the latest occurred-at, so it must follow the order of the changes. */
    @Test
    void stockEventsStayInOrderAfterAChangeByAPodWhoseClockIsAhead() {
        String a = product(5);
        jdbc.update("update stock set updated_at = now() + interval '1 minute' where product_id = ?", a);
        Instant aheadOfUs = jdbc.queryForObject("select updated_at from stock where product_id = ?",
                java.sql.Timestamp.class, a).toInstant();
        String order = orderId();

        grpc("order-service").reserveStock(reserve(order, line(a, 5)));
        grpc("order-service").releaseStock(release(order));

        List<Instant> times = occurredAt(a);
        assertThat(times).as("set, reserved, released").hasSize(3).isSorted().doesNotHaveDuplicates();
        assertThat(times.get(1)).isAfter(aheadOfUs);
    }

    @Test
    void expiredReservationsAreReleased() {
        String a = product(6);
        String order = orderId();
        grpc("order-service").reserveStock(reserve(order, line(a, 2)));
        jdbc.update("update reservation set expires_at = now() - interval '1 minute' where order_id = ?", order);

        expiryJob.releaseExpired();

        assertThat(status(order)).isEqualTo("EXPIRED");
        assertThat(stock(a)).containsExactly(6, 0);
    }

    /**
     * A checkout locks its products in ID order. The job releases one reservation of each product, in the opposite
     * order, while the checkout is halfway.
     */
    @Test
    void theExpiryJobDoesNotDeadlockWithACheckout() throws Exception {
        List<String> products = Stream.of(product(5), product(5)).sorted().toList();
        String lower = products.getFirst();
        String higher = products.getLast();
        String expiredFirst = orderId();
        String expiredSecond = orderId();
        grpc("order-service").reserveStock(reserve(expiredFirst, line(higher, 2)));
        grpc("order-service").reserveStock(reserve(expiredSecond, line(lower, 2)));
        jdbc.update("update reservation set expires_at = now() - interval '2 minutes' where order_id = ?", expiredFirst);
        jdbc.update("update reservation set expires_at = now() - interval '1 minute' where order_id = ?", expiredSecond);
        String lockStock = "select product_id from stock where product_id = ? for update";

        Thread job = Thread.ofVirtual().unstarted(expiryJob::releaseExpired);
        transaction.executeWithoutResult(checkout -> {
            jdbc.queryForObject(lockStock, String.class, lower);
            job.start();
            await(() -> jdbc.queryForObject("select count(*) from pg_locks where not granted", Integer.class) > 0,
                    "the job waiting for the checkout");
            jdbc.queryForObject(lockStock, String.class, higher);
        });
        assertThat(job.join(Duration.ofSeconds(20))).isTrue();

        assertThat(List.of(status(expiredFirst), status(expiredSecond))).containsOnly("EXPIRED");
        assertThat(stock(lower)).containsExactly(5, 0);
        assertThat(stock(higher)).containsExactly(5, 0);
    }

    // ---- payment events (Kafka) ----

    @Test
    void capturedPaymentSellsTheReservedUnits() {
        String a = product(10);
        String order = orderId();
        grpc("order-service").reserveStock(reserve(order, line(a, 3)));

        sendPayment("payment.captured", order);

        await(() -> "COMMITTED".equals(status(order)), "order " + order + " committed");
        assertThat(stock(a)).as("on hand 10-3, nothing reserved").containsExactly(7, 0);
        assertThat(grpc("order-service").releaseStock(release(order)).getReleased()).as("sold units stay sold").isFalse();
    }

    @Test
    void capturedPaymentAfterExpiryTakesAvailableStock() {
        String a = product(10);
        String order = orderId();
        grpc("order-service").reserveStock(reserve(order, line(a, 3)));
        jdbc.update("update reservation set expires_at = now() - interval '1 minute' where order_id = ?", order);
        expiryJob.releaseExpired();

        sendPayment("payment.captured", order);

        await(() -> "COMMITTED".equals(status(order)), "late capture committed");
        assertThat(stock(a)).containsExactly(7, 0);
    }

    @Test
    void failedPaymentReleasesTheReservationAndDuplicatesAreIgnored() {
        String a = product(5);
        String order = orderId();
        grpc("order-service").reserveStock(reserve(order, line(a, 5)));
        UUID eventId = UUID.randomUUID();

        sendPayment("payment.failed", order, eventId, "{\"orderId\":\"" + order + "\",\"reason\":\"declined\"}");
        await(() -> "RELEASED".equals(status(order)), "order " + order + " released");
        assertThat(stock(a)).containsExactly(5, 0);

        // Someone else reserves the units; a redelivered payment.failed must not touch them.
        String other = orderId();
        grpc("order-service").reserveStock(reserve(other, line(a, 5)));
        sendPayment("payment.failed", order, eventId, "{\"orderId\":\"" + order + "\"}");
        sendPayment("payment.failed", "x", UUID.randomUUID(), "not json");
        String marker = orderId();
        grpc("order-service").reserveStock(reserve(marker, line(product(1), 1)));
        sendPayment("payment.captured", marker);
        await(() -> "COMMITTED".equals(status(marker)), "marker committed after the bad events");

        assertThat(stock(a)).containsExactly(5, 5);
    }

    @Test
    void anAuthorizedPaymentKeepsTheReservationUntilItIsCaptured() {
        String a = product(5);
        String order = orderId();
        grpc("order-service").reserveStock(reserve(order, line(a, 3)));
        jdbc.update("update reservation set expires_at = now() - interval '1 minute' where order_id = ?", order);

        sendPayment("payment.authorized", order);
        await(() -> !expires(order), "order " + order + " held");
        expiryJob.releaseExpired();
        ReserveStockResponse retry = grpc("order-service").reserveStock(reserve(order, line(a, 3)));

        assertThat(retry.getResult()).isEqualTo(ReserveStockResponse.Result.RESERVED);
        assertThat(retry.hasExpiresAt()).isFalse();
        assertThat(expires(order)).as("a retry does not start the timer again").isFalse();
        assertThat(stock(a)).containsExactly(5, 3);

        sendPayment("payment.captured", order);
        await(() -> "COMMITTED".equals(status(order)), "order " + order + " committed");
        assertThat(stock(a)).containsExactly(2, 0);
    }

    @Test
    void anAuthorizedPaymentThatFailsStillReleasesTheStock() {
        String a = product(5);
        String order = orderId();
        grpc("order-service").reserveStock(reserve(order, line(a, 3)));
        sendPayment("payment.authorized", order);
        await(() -> !expires(order), "order " + order + " held");

        sendPayment("payment.failed", order);

        await(() -> "RELEASED".equals(status(order)), "order " + order + " released");
        assertThat(stock(a)).containsExactly(5, 0);
    }

    @Test
    void anAuthorizationAfterTheReservationEndedChangesNothing() {
        String a = product(5);
        String order = orderId();
        grpc("order-service").reserveStock(reserve(order, line(a, 3)));
        grpc("order-service").releaseStock(release(order));

        sendPayment("payment.authorized", order);
        String marker = orderId();
        grpc("order-service").reserveStock(reserve(marker, line(product(1), 1)));
        sendPayment("payment.authorized", marker);
        await(() -> !expires(marker), "marker held after the late event");

        assertThat(status(order)).isEqualTo("RELEASED");
        assertThat(expires(order)).isTrue();
        assertThat(stock(a)).containsExactly(5, 0);
    }

    // ---- admin REST ----

    @Test
    void adminSetsOnHandAndCatalogIsTold() {
        String a = "admin-" + UUID.randomUUID().toString().substring(0, 8);

        ResponseEntity<String> response = put("admin", a, "{\"onHand\":12}");

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("\"productId\":\"" + a + "\"", "\"onHand\":12", "\"reserved\":0", "\"available\":12");
        assertThat(outbox("inventory.stock-changed", a)).singleElement().satisfies(p -> assertThat(p).contains("\"available\":12"));
    }

    @Test
    void savingTheSameNumberTellsTheCatalogAgainWithALaterTime() {
        String a = product(5);
        grpc("order-service").reserveStock(reserve(orderId(), line(a, 2)));
        int events = outbox("inventory.stock-changed", a).size();

        assertThat(put("admin", a, "{\"onHand\":5,\"expectedOnHand\":5}").getStatusCode().value()).isEqualTo(200);

        assertThat(outbox("inventory.stock-changed", a)).hasSize(events + 1)
                .last().satisfies(p -> assertThat(p).contains("\"available\":3"));
        assertThat(occurredAt(a)).as("the catalog keeps only a later level").isSorted().doesNotHaveDuplicates();
    }

    @Test
    void adminCannotDropOnHandBelowReserved() {
        String a = product(5);
        grpc("order-service").reserveStock(reserve(orderId(), line(a, 4)));

        ResponseEntity<String> response = put("admin", a, "{\"onHand\":3}");

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getHeaders().getContentType()).hasToString("application/problem+json");
        assertThat(response.getBody()).contains("4 reserved units");
        assertThat(stock(a)).containsExactly(5, 4);
    }

    @Test
    void adminReadsTheStockLevel() {
        String a = product(5);
        grpc("order-service").reserveStock(reserve(orderId(), line(a, 2)));

        ResponseEntity<String> response = get("admin", a);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("\"productId\":\"" + a + "\"", "\"onHand\":5", "\"reserved\":2", "\"available\":3");
    }

    @Test
    void productWithoutStockRowHasNoUnits() {
        String a = "new-" + UUID.randomUUID().toString().substring(0, 8);

        ResponseEntity<String> response = get("admin", a);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("\"onHand\":0", "\"reserved\":0", "\"available\":0");
        assertThat(put("admin", a, "{\"onHand\":4,\"expectedOnHand\":0}").getStatusCode().value()).isEqualTo(200);
        assertThat(stock(a)).containsExactly(4, 0);
    }

    @Test
    void adminEditIsRefusedWhenUnitsWereSoldSinceTheRead() {
        String a = product(5);
        String order = orderId();
        grpc("order-service").reserveStock(reserve(order, line(a, 1)));
        sendPayment("payment.captured", order);
        await(() -> "COMMITTED".equals(status(order)), "order " + order + " committed");
        int events = outbox("inventory.stock-changed", a).size();

        ResponseEntity<String> refused = put("admin", a, "{\"onHand\":6,\"expectedOnHand\":5}");

        assertThat(refused.getStatusCode().value()).isEqualTo(409);
        assertThat(refused.getHeaders().getContentType()).hasToString("application/problem+json");
        assertThat(refused.getBody()).contains("changed from 5 to 4");
        assertThat(stock(a)).containsExactly(4, 0);
        assertThat(outbox("inventory.stock-changed", a)).hasSize(events);

        assertThat(put("admin", a, "{\"onHand\":6,\"expectedOnHand\":4}").getStatusCode().value()).isEqualTo(200);
        assertThat(stock(a)).containsExactly(6, 0);
    }

    @Test
    void readingStockChecksTokenRoleAndProductId() {
        assertThat(get(null, "p-1").getStatusCode().value()).isEqualTo(401);
        assertThat(get("customer", "p-1").getStatusCode().value()).isEqualTo(403);
        assertThat(get("order-service", "p-1").getStatusCode().value()).isEqualTo(403);
        assertThat(get("admin", "bad id!").getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void adminEndpointChecksTokenRoleAndBody() {
        assertThat(put("admin", "p-1", "{\"onHand\":1,\"expectedOnHand\":-1}").getStatusCode().value()).isEqualTo(400);
        assertThat(put(null, "p-1", "{\"onHand\":1}").getStatusCode().value()).isEqualTo(401);
        assertThat(put("customer", "p-1", "{\"onHand\":1}").getStatusCode().value()).isEqualTo(403);
        assertThat(put("order-service", "p-1", "{\"onHand\":1}").getStatusCode().value()).isEqualTo(403);
        assertThat(put("admin", "p-1", "{\"onHand\":-1}").getStatusCode().value()).isEqualTo(400);
        assertThat(put("admin", "p-1", "{}").getStatusCode().value()).isEqualTo(400);
        assertThat(put("admin", "bad id!", "{\"onHand\":1}").getStatusCode().value()).isEqualTo(400);
    }

    // ---- helpers ----

    private InventoryServiceGrpc.InventoryServiceBlockingStub grpc(String token) {
        synchronized (InventoryServiceIT.class) {
            if (channel == null) {
                channel = ManagedChannelBuilder.forAddress("127.0.0.1", GRPC_PORT.get()).usePlaintext().build();
            }
        }
        InventoryServiceGrpc.InventoryServiceBlockingStub stub = InventoryServiceGrpc.newBlockingStub(channel)
                .withDeadlineAfter(Duration.ofSeconds(20));
        if (token == null) {
            return stub;
        }
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
        return stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    private static ReserveStockRequest reserve(String orderId, StockLine... lines) {
        return ReserveStockRequest.newBuilder().setOrderId(orderId).addAllLines(List.of(lines)).build();
    }

    private static ReleaseStockRequest release(String orderId) {
        return ReleaseStockRequest.newBuilder().setOrderId(orderId).setReason("test").build();
    }

    private static StockLine line(String productId, int quantity) {
        return StockLine.newBuilder().setProductId(productId).setQuantity(quantity).build();
    }

    private static String orderId() {
        return "order-" + UUID.randomUUID();
    }

    /** A fresh product with this many units on hand, set through the admin API. */
    private String product(int onHand) {
        String productId = "prod-" + UUID.randomUUID().toString().substring(0, 8);
        setStock(productId, onHand);
        return productId;
    }

    private void setStock(String productId, int onHand) {
        assertThat(put("admin", productId, "{\"onHand\":" + onHand + "}").getStatusCode().value()).isEqualTo(200);
    }

    private ResponseEntity<String> put(String token, String productId, String body) {
        RestClient.RequestBodySpec request = RestClient.create("http://127.0.0.1:" + httpPort).put()
                .uri("/v1/admin/stock/{id}", productId).contentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request.body(body).retrieve().onStatus(HttpStatusCode::isError, (req, res) -> { }).toEntity(String.class);
    }

    private ResponseEntity<String> get(String token, String productId) {
        RestClient.RequestHeadersSpec<?> request = RestClient.create("http://127.0.0.1:" + httpPort).get()
                .uri("/v1/admin/stock/{id}", productId);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request.retrieve().onStatus(HttpStatusCode::isError, (req, res) -> { }).toEntity(String.class);
    }

    /** [onHand, reserved] */
    private List<Integer> stock(String productId) {
        return jdbc.queryForObject("select on_hand, reserved from stock where product_id = ?",
                (rs, row) -> List.of(rs.getInt(1), rs.getInt(2)), productId);
    }

    private boolean expires(String orderId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select expires_at is not null from reservation where order_id = ?", Boolean.class, orderId));
    }

    private String status(String orderId) {
        List<String> found = jdbc.queryForList("select status from reservation where order_id = ?", String.class, orderId);
        return found.isEmpty() ? null : found.getFirst();
    }

    private List<String> outbox(String topic, String key) {
        return jdbc.queryForList("select payload::text from platform.outbox where topic = ? and message_key = ? order by seq",
                String.class, topic, key);
    }

    /** Times of the product's stock events, in the order they were written. */
    private List<Instant> occurredAt(String productId) {
        return jdbc.queryForList("select occurred_at from platform.outbox where topic = "
                + "'inventory.stock-changed' and message_key = ? order by seq", java.sql.Timestamp.class, productId).stream()
                .map(java.sql.Timestamp::toInstant).toList();
    }

    private static void sendPayment(String topic, String orderId) {
        sendPayment(topic, orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
    }

    private static void sendPayment(String topic, String key, UUID eventId, String payload) {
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

    private static void await(Supplier<Boolean> condition, String what) {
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
