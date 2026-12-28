package se.aurellgoods.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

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
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.order.checkout.InventoryClient;
import se.aurellgoods.order.clients.DependencyUnavailableException;
import se.aurellgoods.order.saga.SagaTimeoutJob;
import se.aurellgoods.testsupport.Containers;

/**
 * order-service against real Postgres, Kafka and Redis, with fakes for the identity provider, catalog-service and
 * inventory-service (FakeDependencies). Covers the cart, checkout, order reads, the saga events and the timeout job.
 */
@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "order.timeout-interval=1h",
        "platform.outbox.poll-interval=100ms"
})
class OrderServiceIT {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = Containers.postgres();

    @ServiceConnection
    static final KafkaContainer KAFKA = Containers.kafka();

    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = Containers.redis();

    static {
        Containers.start(POSTGRES, KAFKA, REDIS);
    }

    static final List<String> SAGA_TOPICS = List.of("inventory.reservation-failed", "payment.authorized",
            "payment.captured", "payment.failed", "fulfillment.packed", "fulfillment.shipped");
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final String RETURN_URL = "http://localhost:3000/checkout/return";

    static final FakeDependencies FAKES;

    static {
        try {
            FAKES = new FakeDependencies();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void dependencies(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.client.provider.identity.token-uri", FAKES::tokenUri);
        registry.add("spring.security.oauth2.client.registration.order-service.client-secret", () -> "test-secret");
        registry.add("order.catalog-graphql-url", FAKES::graphqlUrl);
        registry.add("spring.grpc.client.channel.inventory.target", FAKES::grpcTarget);
    }

    @Value("${local.server.port}")
    private int httpPort;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private JsonMapper json;

    @Autowired
    private SagaTimeoutJob timeoutJob;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private InventoryClient inventory;

    @Autowired
    private OAuth2AuthorizedClientService serviceTokens;

    /** Shopper and admin tokens; the platform's real converter maps the roles. */
    @TestConfiguration
    static class TestTokens {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> switch (token) {
                case "anna" -> jwt(token, "anna-sub", "customer", "anna@example.com");
                case "bertil" -> jwt(token, "bertil-sub", "customer", null);
                case "admin" -> jwt(token, "admin-sub", "admin", "admin@example.com");
                case "warehouse" -> jwt(token, "warehouse-sub", "warehouse", null);
                case "fulfillment" -> Jwt.withTokenValue(token).header("alg", "RS256").subject("fulfillment-sa")
                        .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).claim("scope", "orders.read")
                        .build();
                default -> throw new BadJwtException("invalid token");
            };
        }

        private static Jwt jwt(String token, String sub, String role, String email) {
            Jwt.Builder builder = Jwt.withTokenValue(token).header("alg", "RS256").subject(sub)
                    .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).claim("roles", List.of(role));
            return email == null ? builder.build() : builder.claim("email", email).build();
        }
    }

    @BeforeAll
    static void createTopics() throws Exception {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(SAGA_TOPICS.stream().map(topic -> new NewTopic(topic, 1, (short) 1)).toList()).all().get();
        }
    }

    @AfterAll
    static void stopFakes() {
        FAKES.stop();
    }

    // ---- security ----

    /** The start-up warm-up runs checkout's queries against the real stores and leaves no order behind. */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @SuppressWarnings("unchecked")
    void checkoutWarmUpLeavesNoTrace(CapturedOutput output) {
        long orders = jdbc.queryForObject("select count(*) from orders", Long.class);

        context.getBean("checkoutWarmUp", ApplicationListener.class).onApplicationEvent(null);

        assertThat(output).contains("Checkout warm-up: database read in", "Checkout warm-up: database write in",
                "Checkout warm-up: Redis read in");
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(orders);
        assertThat(jdbc.queryForObject("select count(*) from order_line where product_id = 'warm-up'", Long.class))
                .isZero();
    }

    @Test
    void everyEndpointNeedsAToken() {
        for (String path : List.of("/v1/cart", "/v1/orders", "/v1/admin/orders")) {
            assertThat(call(HttpMethod.GET, path, null, null).getStatusCode().value()).as(path).isEqualTo(401);
        }
        assertThat(call(HttpMethod.GET, "/v1/cart", "garbage", null).getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void rolesAreEnforced() {
        assertThat(call(HttpMethod.GET, "/v1/cart", "admin", null).getStatusCode().value()).isEqualTo(403);
        assertThat(call(HttpMethod.GET, "/v1/orders", "warehouse", null).getStatusCode().value()).isEqualTo(403);
        assertThat(call(HttpMethod.GET, "/v1/admin/orders", "anna", null).getStatusCode().value()).isEqualTo(403);
        assertThat(checkout("anna", UUID.randomUUID(), address()).getStatusCode().value()).as("empty cart, but allowed")
                .isEqualTo(400);
        assertThat(checkout("admin", UUID.randomUUID(), address()).getStatusCode().value()).isEqualTo(403);
    }

    // ---- cart ----

    @Test
    void cartUsesCatalogNamesAndPrices() {
        String mug = product("Mug", 12_900, 5);
        String pan = product("Pan", 52_400, 2);

        add("bertil", mug, 1);
        add("bertil", pan, 1);
        JsonNode cart = body(add("bertil", mug, 2));

        assertThat(cart.path("lines")).hasSize(2);
        JsonNode first = cart.path("lines").get(0);
        assertThat(first.path("productId").asString()).as("order of adding").isEqualTo(mug);
        assertThat(first.path("name").asString()).isEqualTo("Mug");
        assertThat(first.path("slug").asString()).isEqualTo(mug + "-slug");
        assertThat(first.path("quantity").asInt()).isEqualTo(3);
        assertThat(first.path("unitPrice").path("amount").asLong()).isEqualTo(12_900);
        assertThat(first.path("lineTotal").path("amount").asLong()).isEqualTo(38_700);
        assertThat(first.path("stockAvailable").asInt()).isEqualTo(5);
        assertThat(cart.path("total").path("amount").asLong()).isEqualTo(38_700 + 52_400);
        assertThat(cart.path("total").path("currency").asString()).isEqualTo("SEK");
        assertThat(cart.path("itemCount").asInt()).isEqualTo(4);

        cart = body(call(HttpMethod.PATCH, "/v1/cart/items/" + mug, "bertil", Map.of("quantity", 1)));
        assertThat(cart.path("itemCount").asInt()).isEqualTo(2);
        cart = body(call(HttpMethod.DELETE, "/v1/cart/items/" + pan, "bertil", null));
        assertThat(cart.path("lines")).hasSize(1);
        assertThat(body(call(HttpMethod.GET, "/v1/cart", "anna", null)).path("lines").toString())
                .as("carts are per shopper").doesNotContain(mug);

        FAKES.products.remove(mug);
        assertThat(body(call(HttpMethod.GET, "/v1/cart", "bertil", null)).path("lines"))
                .as("a product that left the catalog is not shown").isEmpty();
        call(HttpMethod.DELETE, "/v1/cart/items/" + mug, "bertil", null);
    }

    @Test
    void cartRejectsBadChanges() {
        String mug = product("Mug", 12_900, 5);
        assertThat(add("bertil", "no-such-product", 1).getStatusCode().value()).isEqualTo(404);
        assertThat(add("bertil", mug, 0).getStatusCode().value()).isEqualTo(400);
        assertThat(add("bertil", mug, 100).getStatusCode().value()).isEqualTo(400);
        assertThat(add("bertil", "bad id!", 1).getStatusCode().value()).isEqualTo(400);
        assertThat(add("bertil", mug, 98).getStatusCode().value()).isEqualTo(200);
        assertThat(add("bertil", mug, 2).getStatusCode().value()).as("over 99 in total").isEqualTo(400);
        assertThat(body(call(HttpMethod.GET, "/v1/cart", "bertil", null)).path("itemCount").asInt()).isEqualTo(98);
        assertThat(call(HttpMethod.PATCH, "/v1/cart/items/not-in-cart", "bertil", Map.of("quantity", 1))
                .getStatusCode().value()).isEqualTo(404);
        call(HttpMethod.DELETE, "/v1/cart/items/" + mug, "bertil", null);
    }

    @Test
    void catalogOutageIs503() {
        product("Mug", 12_900, 5);
        String mug = product("Mug 2", 100, 5);
        add("bertil", mug, 1);
        FAKES.catalogDown.set(true);
        try {
            ResponseEntity<String> response = call(HttpMethod.GET, "/v1/cart", "bertil", null);
            assertThat(response.getStatusCode().value()).isEqualTo(503);
            assertThat(response.getHeaders().getContentType()).hasToString("application/problem+json");
        } finally {
            FAKES.catalogDown.set(false);
            call(HttpMethod.DELETE, "/v1/cart/items/" + mug, "bertil", null);
        }
    }

    // ---- checkout ----

    @Test
    void checkoutReservesStockCreatesTheOrderAndEmptiesTheCart() {
        String mug = product("Mug", 12_900, 5);
        String pan = product("Pan", 52_400, 2);
        add("anna", mug, 2);
        add("anna", pan, 1);

        ResponseEntity<String> response = checkout("anna", UUID.randomUUID(), address());

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        JsonNode order = body(response).path("order");
        assertThat(body(response).has("nextAction")).isFalse();
        String orderId = order.path("id").asString();
        assertThat(order.path("number").asString()).matches("SO-1\\d{5}");
        assertThat(order.path("customerId").asString()).isEqualTo("anna-sub");
        assertThat(order.path("customerEmail").asString()).isEqualTo("anna@example.com");
        assertThat(order.path("status").asString()).isEqualTo("STOCK_RESERVED");
        assertThat(order.path("history").findValuesAsString("status")).containsExactly("PLACED", "STOCK_RESERVED");
        assertThat(order.path("total").path("amount").asLong()).isEqualTo(2 * 12_900 + 52_400);
        assertThat(order.path("lines").findValuesAsString("name")).containsExactly("Mug", "Pan");
        assertThat(order.path("shippingAddress").path("postalCode").asString()).isEqualTo("114 55");
        assertThat(order.has("trackingNumber")).isFalse();

        assertThat(FAKES.reserveCalls).filteredOn(r -> r.getOrderId().equals(orderId)).singleElement()
                .satisfies(r -> assertThat(r.getLinesList()).extracting(l -> l.getProductId() + "x" + l.getQuantity())
                        .containsExactlyInAnyOrder(mug + "x2", pan + "x1"));
        assertThat(FAKES.grpcAuthorizations).as("order-service's own token, never the shopper's")
                .allMatch(("Bearer " + FakeDependencies.SERVICE_TOKEN)::equals);
        assertThat(FAKES.catalogAuthorizations).allMatch(("Bearer " + FakeDependencies.SERVICE_TOKEN)::equals);
        assertThat(body(call(HttpMethod.GET, "/v1/cart", "anna", null)).path("lines")).isEmpty();

        String placed = outbox("order.placed", orderId);
        assertThat(placed).contains("\"returnUrl\":\"" + RETURN_URL + "?orderId=" + orderId + "\"",
                "\"customerId\":\"anna-sub\"", "\"amount\":78200");
        assertThat(placed).as("no personal data in events").doesNotContain("anna@example.com", "Storgatan", "Anna");
    }

    @Test
    void checkoutIsIdempotentPerKey() {
        String mug = product("Mug", 12_900, 5);
        add("bertil", mug, 1);
        UUID key = UUID.randomUUID();

        JsonNode first = body(checkout("bertil", key, address())).path("order");
        int reserveCalls = FAKES.reserveCalls.size();
        ResponseEntity<String> retry = checkout("bertil", key, address());

        assertThat(retry.getStatusCode().value()).isEqualTo(201);
        assertThat(body(retry).path("order").path("id").asString()).isEqualTo(first.path("id").asString());
        assertThat(FAKES.reserveCalls).as("nothing reserved twice").hasSize(reserveCalls);
        assertThat(first.path("customerEmail").asString()).as("no email claim: the address's").isEqualTo("anna@example.com");
        assertThat(checkout("anna", key, address()).getStatusCode().value())
                .as("the same key from another shopper is a different order").isEqualTo(400);
    }

    /** The first attempt created the order but died before it emptied the cart: the cart is still what was ordered. */
    @Test
    void aRetryEmptiesTheCartItsOrderCameFrom() {
        String mug = product("Mug", 12_900, 5);
        add("bertil", mug, 2);
        UUID key = UUID.randomUUID();
        checkout("bertil", key, address());
        add("bertil", mug, 2);

        assertThat(checkout("bertil", key, address()).getStatusCode().value()).isEqualTo(201);

        assertThat(body(call(HttpMethod.GET, "/v1/cart", "bertil", null)).path("lines")).isEmpty();
    }

    @Test
    void aRetryKeepsACartThatHasChangedSinceTheOrder() {
        String mug = product("Mug", 12_900, 5);
        add("bertil", mug, 2);
        UUID key = UUID.randomUUID();
        checkout("bertil", key, address());
        add("bertil", mug, 1);

        assertThat(checkout("bertil", key, address()).getStatusCode().value()).isEqualTo(201);

        assertThat(body(call(HttpMethod.GET, "/v1/cart", "bertil", null)).path("itemCount").asInt()).isEqualTo(1);
        call(HttpMethod.DELETE, "/v1/cart/items/" + mug, "bertil", null);
    }

    @Test
    void aRetryAfterALostReservationAnswerCreatesTheOrder() {
        String mug = product("Mug", 12_900, 5);
        add("bertil", mug, 1);
        UUID key = UUID.randomUUID();
        FAKES.loseNextAnswer.set(true);
        assertThat(checkout("bertil", key, address()).getStatusCode().value()).isEqualTo(503);

        assertThat(checkout("bertil", key, address()).getStatusCode().value()).isEqualTo(201);

        assertThat(FAKES.stock.get(mug)).as("reserved once").isEqualTo(4);
    }

    @Test
    void aRetryWithAnotherCartNeedsANewKey() {
        String mug = product("Mug", 12_900, 10);
        add("bertil", mug, 1);
        UUID key = UUID.randomUUID();
        FAKES.loseNextAnswer.set(true);
        assertThat(checkout("bertil", key, address()).getStatusCode().value()).isEqualTo(503);
        add("bertil", mug, 4);

        assertRetryConflicts(key, 5);

        JsonNode order = body(checkout("bertil", UUID.randomUUID(), address())).path("order");
        assertThat(order.path("lines").get(0).path("quantity").asInt()).isEqualTo(5);
    }

    @Test
    void aRetryAfterTheReservationExpiredNeedsANewKey() {
        String mug = product("Mug", 12_900, 10);
        add("bertil", mug, 1);
        UUID key = UUID.randomUUID();
        FAKES.loseNextAnswer.set(true);
        assertThat(checkout("bertil", key, address()).getStatusCode().value()).isEqualTo(503);
        FAKES.expiredOrders.add(FAKES.reserveCalls.getLast().getOrderId());

        assertRetryConflicts(key, 1);

        assertThat(checkout("bertil", UUID.randomUUID(), address()).getStatusCode().value()).isEqualTo(201);
    }

    /** The first request is overtaken by a second one with the same key and a bigger cart. */
    @Test
    void aConflictReturnsTheOrderAParallelRequestCreated() {
        String mug = product("Mug", 12_900, 10);
        add("bertil", mug, 1);
        UUID key = UUID.randomUUID();
        AtomicReference<ResponseEntity<String>> parallel = new AtomicReference<>();
        FAKES.beforeNextReserve.set(() -> {
            add("bertil", mug, 1);
            parallel.set(checkout("bertil", key, address()));
        });

        ResponseEntity<String> overtaken = checkout("bertil", key, address());

        assertThat(parallel.get().getStatusCode().value()).isEqualTo(201);
        assertThat(overtaken.getStatusCode().value()).isEqualTo(201);
        assertThat(body(overtaken).path("order").path("id").asString())
                .isEqualTo(body(parallel.get()).path("order").path("id").asString());
    }

    private void assertRetryConflicts(UUID key, int itemsKept) {
        ResponseEntity<String> retry = checkout("bertil", key, address());
        assertThat(retry.getStatusCode().value()).isEqualTo(409);
        assertThat(body(retry).path("detail").asString()).contains("Check your cart");
        assertThat(jdbc.queryForObject("select count(*) from orders where id = ?::uuid", Integer.class,
                FAKES.reserveCalls.getLast().getOrderId())).isZero();
        assertThat(body(call(HttpMethod.GET, "/v1/cart", "bertil", null)).path("itemCount").asInt()).isEqualTo(itemsKept);
    }

    @Test
    void notEnoughStockIs409AndKeepsTheCart() {
        String last = product("Last lamp", 99_900, 1);
        add("bertil", last, 2);

        ResponseEntity<String> response = checkout("bertil", UUID.randomUUID(), address());

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(body(response).path("shortages").get(0).path("productId").asString()).isEqualTo(last);
        assertThat(body(response).path("shortages").get(0).path("available").asInt()).isEqualTo(1);
        assertThat(body(call(HttpMethod.GET, "/v1/cart", "bertil", null)).path("itemCount").asInt()).isEqualTo(2);
        call(HttpMethod.DELETE, "/v1/cart/items/" + last, "bertil", null);
    }

    @Test
    void checkoutValidatesTheRequest() {
        String mug = product("Mug", 12_900, 5);
        add("bertil", mug, 1);
        try {
            assertThat(call(HttpMethod.POST, "/v1/checkout", "bertil", Map.of("shippingAddress", address(),
                    "returnUrl", RETURN_URL)).getStatusCode().value()).as("no Idempotency-Key").isEqualTo(400);

            Map<String, Object> badAddress = new java.util.HashMap<>(address());
            badAddress.put("postalCode", "1234");
            ResponseEntity<String> invalid = checkout("bertil", UUID.randomUUID(), badAddress);
            assertThat(invalid.getStatusCode().value()).isEqualTo(400);
            assertThat(body(invalid).path("errors").findValuesAsString("field")).contains("shippingAddress.postalCode");

            for (String url : List.of("https://evil.example/return", "http://localhost:3001/x", "javascript:alert(1)",
                    "http://user@localhost:3000/x", "not a url")) {
                assertThat(checkout("bertil", UUID.randomUUID(), address(), url).getStatusCode().value()).as(url)
                        .isEqualTo(400);
            }

            FAKES.products.remove(mug);
            ResponseEntity<String> gone = checkout("bertil", UUID.randomUUID(), address());
            assertThat(gone.getStatusCode().value()).isEqualTo(409);
            assertThat(body(gone).path("unavailable").get(0).asString()).isEqualTo(mug);
        } finally {
            call(HttpMethod.DELETE, "/v1/cart/items/" + mug, "bertil", null);
        }
    }

    @Test
    void inventoryOutageIs503() {
        String mug = product("Mug", 12_900, 5);
        add("bertil", mug, 1);
        FAKES.inventoryDown.set(true);
        try {
            assertThat(checkout("bertil", UUID.randomUUID(), address()).getStatusCode().value()).isEqualTo(503);
        } finally {
            FAKES.inventoryDown.set(false);
            call(HttpMethod.DELETE, "/v1/cart/items/" + mug, "bertil", null);
        }
    }

    @Test
    void loginServerOutageIs503() {
        String mug = product("Mug", 12_900, 5);
        add("bertil", mug, 1);
        loginServerDown();
        try {
            assertThat(call(HttpMethod.GET, "/v1/cart", "bertil", null).getStatusCode().value()).isEqualTo(503);
            assertThat(checkout("bertil", UUID.randomUUID(), address()).getStatusCode().value()).isEqualTo(503);
            // The token can also run out between checkout's catalog and inventory calls.
            assertThatThrownBy(() -> inventory.reserve(UUID.randomUUID(), new TreeMap<>(Map.of(mug, 1))))
                    .isInstanceOf(DependencyUnavailableException.class);
        } finally {
            FAKES.loginServerDown.set(false);
        }
        assertThat(call(HttpMethod.GET, "/v1/cart", "bertil", null).getStatusCode().value()).as("recovers").isEqualTo(200);
        call(HttpMethod.DELETE, "/v1/cart/items/" + mug, "bertil", null);
    }

    @Test
    void serviceTokenIsReused() {
        String mug = product("Mug", 12_900, 5);
        add("bertil", mug, 1);
        int tokenRequests = FAKES.tokenRequests.get();
        call(HttpMethod.GET, "/v1/cart", "bertil", null);
        call(HttpMethod.GET, "/v1/cart", "bertil", null);
        assertThat(FAKES.tokenRequests.get()).as("cached until shortly before it expires").isEqualTo(tokenRequests);
        call(HttpMethod.DELETE, "/v1/cart/items/" + mug, "bertil", null);
    }

    // ---- order reads ----

    @Test
    void shoppersSeeOnlyTheirOwnOrders() {
        String annas = placeOrder("anna");
        String bertils = placeOrder("bertil");

        assertThat(body(call(HttpMethod.GET, "/v1/orders", "anna", null)).findValuesAsString("id"))
                .contains(annas).doesNotContain(bertils);
        assertThat(call(HttpMethod.GET, "/v1/orders/" + annas, "anna", null).getStatusCode().value()).isEqualTo(200);
        assertThat(call(HttpMethod.GET, "/v1/orders/" + bertils, "anna", null).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/v1/orders/not-a-uuid", "anna", null).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/v1/orders/not-a-uuid", "admin", null).getStatusCode().value())
                .as("role checked before the ID").isEqualTo(403);
        assertThat(call(HttpMethod.GET, "/v1/admin/orders/not-a-uuid", "anna", null).getStatusCode().value())
                .isEqualTo(403);
        assertThat(body(call(HttpMethod.GET, "/v1/admin/orders/not-a-uuid", "admin", null)).path("detail").asString())
                .isEqualTo("Order not found.");
    }

    @Test
    void adminsSearchAllOrders() {
        String annas = placeOrder("anna");
        String bertils = placeOrder("bertil");
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Europe/Stockholm"));

        assertThat(body(call(HttpMethod.GET, "/v1/admin/orders", "admin", null)).findValuesAsString("id"))
                .contains(annas, bertils);
        assertThat(body(call(HttpMethod.GET, "/v1/admin/orders?status=STOCK_RESERVED&from=" + today + "&to=" + today,
                "admin", null)).findValuesAsString("id")).contains(annas, bertils);
        assertThat(body(call(HttpMethod.GET, "/v1/admin/orders?to=" + today.minusDays(1), "admin", null)))
                .as("nothing before today").isEmpty();
        assertThat(body(call(HttpMethod.GET, "/v1/admin/orders?status=SHIPPED&from=" + today, "admin", null))
                .findValuesAsString("id")).doesNotContain(annas);
        assertThat(call(HttpMethod.GET, "/v1/admin/orders?status=NOPE", "admin", null).getStatusCode().value())
                .isEqualTo(400);
        assertThat(body(call(HttpMethod.GET, "/v1/admin/orders/" + bertils, "admin", null)).path("customerId").asString())
                .isEqualTo("bertil-sub");
        assertThat(call(HttpMethod.GET, "/v1/admin/orders/" + UUID.randomUUID(), "admin", null).getStatusCode().value())
                .isEqualTo(404);
    }

    @Test
    void servicesWithOrdersReadSeeSingleOrdersOnly() {
        String annas = placeOrder("anna");

        var order = body(call(HttpMethod.GET, "/v1/admin/orders/" + annas, "fulfillment", null));
        assertThat(order.path("shippingAddress").path("fullName").asString()).isNotBlank();
        assertThat(call(HttpMethod.GET, "/v1/admin/orders", "fulfillment", null).getStatusCode().value()).isEqualTo(403);
        assertThat(call(HttpMethod.GET, "/v1/orders/" + annas, "fulfillment", null).getStatusCode().value()).isEqualTo(403);
    }

    // ---- saga ----

    @Test
    void happyPathReachesShippedWithTracking() {
        String orderId = placeOrder("anna");

        send("payment.captured", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
        awaitStatus(orderId, "PAYMENT_CAPTURED");
        send("fulfillment.packed", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
        awaitStatus(orderId, "PACKED");
        send("fulfillment.shipped", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId
                + "\",\"trackingNumber\":\"PN123456789SE\",\"trackingUrl\":\"https://tracking.postnord.com/se/?id=PN123456789SE\"}");
        awaitStatus(orderId, "SHIPPED");

        JsonNode order = body(call(HttpMethod.GET, "/v1/orders/" + orderId, "anna", null));
        assertThat(order.path("trackingNumber").asString()).isEqualTo("PN123456789SE");
        assertThat(order.path("trackingUrl").asString()).startsWith("https://tracking.postnord.com/");
        assertThat(order.path("history").findValuesAsString("status"))
                .containsExactly("PLACED", "STOCK_RESERVED", "PAYMENT_CAPTURED", "PACKED", "SHIPPED");
    }

    @Test
    void shippedMayOvertakePackedAndUnsafeTrackingLinksAreDropped() {
        String orderId = placeOrder("anna");
        send("payment.captured", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
        awaitStatus(orderId, "PAYMENT_CAPTURED");

        send("fulfillment.shipped", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId
                + "\",\"trackingNumber\":\"PN1\",\"trackingUrl\":\"javascript:alert(1)\"}");
        awaitStatus(orderId, "SHIPPED");
        send("fulfillment.packed", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
        awaitEarlierEvents("fulfillment.packed", orderId, "PACKED");

        JsonNode order = body(call(HttpMethod.GET, "/v1/orders/" + orderId, "anna", null));
        assertThat(order.path("status").asString()).as("a late packed event changes nothing").isEqualTo("SHIPPED");
        assertThat(order.has("trackingUrl")).isFalse();
    }

    @Test
    void packedMayOvertakeThePaymentAndTheTimerLeavesTheOrderAlone() {
        String orderId = placeOrder("anna");

        send("fulfillment.packed", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
        awaitStatus(orderId, "PACKED");
        jdbc.update("update orders set updated_at = now() - interval '16 minutes' where id = ?::uuid", orderId);
        timeoutJob.cancelTimedOut();
        send("payment.captured", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
        awaitEarlierEvents("payment.captured", orderId, "PAYMENT_CAPTURED");

        assertThat(status(orderId)).as("neither the timer nor the late payment event moves it back").isEqualTo("PACKED");
        assertThat(FAKES.releasedOrders).doesNotContain(orderId);
    }

    @Test
    void shippedMayOvertakeThePaymentAndKeepsTheTracking() {
        String orderId = placeOrder("anna");

        send("fulfillment.shipped", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId
                + "\",\"trackingNumber\":\"PN123456789SE\"}");
        awaitStatus(orderId, "SHIPPED");
        send("payment.captured", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
        awaitEarlierEvents("payment.captured", orderId, "PAYMENT_CAPTURED");

        JsonNode order = body(call(HttpMethod.GET, "/v1/orders/" + orderId, "anna", null));
        assertThat(order.path("status").asString()).isEqualTo("SHIPPED");
        assertThat(order.path("trackingNumber").asString()).isEqualTo("PN123456789SE");
        assertThat(order.path("history").findValuesAsString("status"))
                .containsExactly("PLACED", "STOCK_RESERVED", "SHIPPED");
    }

    @Test
    void anEndedOrderIsNeverPackedOrShipped() {
        String orderId = placeOrder("anna");
        send("payment.failed", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
        awaitStatus(orderId, "PAYMENT_FAILED");

        send("fulfillment.packed", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
        send("fulfillment.shipped", orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId
                + "\",\"trackingNumber\":\"PN1\"}");
        awaitEarlierEvents("fulfillment.packed", orderId, "PACKED");
        awaitEarlierEvents("fulfillment.shipped", orderId, "SHIPPED");

        assertThat(status(orderId)).isEqualTo("PAYMENT_FAILED");
    }

    @Test
    void failuresEndTheSagaAndDuplicatesOrJunkAreIgnored() {
        String failed = placeOrder("anna");
        String cancelled = placeOrder("anna");
        UUID eventId = UUID.randomUUID();

        send("payment.failed", failed, eventId, "{\"orderId\":\"" + failed + "\"}");
        awaitStatus(failed, "PAYMENT_FAILED");
        send("payment.failed", failed, eventId, "{\"orderId\":\"" + failed + "\"}");
        send("payment.captured", failed, UUID.randomUUID(), "{\"orderId\":\"" + failed + "\"}");
        send("payment.captured", "x", UUID.randomUUID(), "not json");
        send("payment.captured", "x", UUID.randomUUID(), "{\"orderId\":\"not-a-uuid\"}");
        send("fulfillment.shipped", cancelled, UUID.randomUUID(), "{\"orderId\":\"" + cancelled + "\"}");
        send("payment.captured", UUID.randomUUID().toString(), UUID.randomUUID(),
                "{\"orderId\":\"" + UUID.randomUUID() + "\"}");
        send("inventory.reservation-failed", cancelled, UUID.randomUUID(),
                "{\"orderId\":\"" + cancelled + "\",\"reason\":\"INSUFFICIENT_STOCK\",\"shortages\":[]}");
        awaitStatus(cancelled, "CANCELLED");

        JsonNode order = body(call(HttpMethod.GET, "/v1/orders/" + failed, "anna", null));
        assertThat(order.path("status").asString()).isEqualTo("PAYMENT_FAILED");
        assertThat(order.path("history").findValuesAsString("status"))
                .as("the duplicate was skipped").containsExactly("PLACED", "STOCK_RESERVED", "PAYMENT_FAILED");
    }

    @Test
    void ordersWaitingTooLongForPaymentAreCancelledAndReleased() {
        String stuck = placeOrder("anna");
        String fresh = placeOrder("anna");
        jdbc.update("update orders set updated_at = now() - interval '16 minutes' where id = ?::uuid", stuck);

        timeoutJob.cancelTimedOut();

        assertThat(status(stuck)).isEqualTo("CANCELLED");
        assertThat(status(fresh)).isEqualTo("STOCK_RESERVED");
        assertThat(FAKES.releasedOrders).contains(stuck).doesNotContain(fresh);
        assertThat(body(call(HttpMethod.GET, "/v1/orders/" + stuck, "anna", null)).path("history").get(2)
                .path("detail").asString()).contains("not completed in time");
    }

    @Test
    void theTimeoutJobFinishesDuringALoginServerOutage() {
        String first = placeOrder("anna");
        String second = placeOrder("anna");
        makeOld(first);
        makeOld(second);
        loginServerDown();
        try {
            timeoutJob.cancelTimedOut();
        } finally {
            FAKES.loginServerDown.set(false);
        }

        assertThat(List.of(status(first), status(second))).containsOnly("CANCELLED");
    }

    @Test
    void anAuthorizedPaymentStopsTheTimeoutUntilItIsCaptured() {
        String orderId = placeOrder("anna");
        sendOrderEvent("payment.authorized", orderId);
        awaitAuthorized(orderId);
        makeOld(orderId);

        timeoutJob.cancelTimedOut();

        assertThat(status(orderId)).isEqualTo("STOCK_RESERVED");
        assertThat(FAKES.releasedOrders).doesNotContain(orderId);
        sendOrderEvent("payment.captured", orderId);
        awaitStatus(orderId, "PAYMENT_CAPTURED");
    }

    @Test
    void anAuthorizedPaymentMayStillFail() {
        String orderId = placeOrder("anna");
        sendOrderEvent("payment.authorized", orderId);
        awaitAuthorized(orderId);

        sendOrderEvent("payment.failed", orderId);

        awaitStatus(orderId, "PAYMENT_FAILED");
    }

    @Test
    void aLateAuthorizationDoesNotReviveACancelledOrder() {
        String orderId = placeOrder("anna");
        makeOld(orderId);
        timeoutJob.cancelTimedOut();

        sendOrderEvent("payment.authorized", orderId);
        String marker = placeOrder("anna");
        send("payment.authorized", orderId, UUID.randomUUID(), "{\"orderId\":\"" + marker + "\"}");
        awaitAuthorized(marker);

        assertThat(status(orderId)).isEqualTo("CANCELLED");
        assertThat(authorized(orderId)).isFalse();
    }

    // ---- helpers ----

    /** The login server fails, and order-service has no token left from before. */
    private void loginServerDown() {
        FAKES.loginServerDown.set(true);
        serviceTokens.removeAuthorizedClient("order-service", "order-service");
    }

    private static void sendOrderEvent(String topic, String orderId) {
        send(topic, orderId, UUID.randomUUID(), "{\"orderId\":\"" + orderId + "\"}");
    }

    private void makeOld(String orderId) {
        jdbc.update("update orders set updated_at = now() - interval '16 minutes' where id = ?::uuid", orderId);
    }

    private boolean authorized(String orderId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select payment_authorized_at is not null from orders where id = ?::uuid", Boolean.class, orderId));
    }

    private void awaitAuthorized(String orderId) {
        await(() -> authorized(orderId), "order " + orderId + " authorized");
    }

    /** Waits until the events already sent with this key are handled: a new order's event follows them in the partition. */
    private void awaitEarlierEvents(String topic, String key, String markerStatus) {
        String marker = placeOrder("anna");
        send(topic, key, UUID.randomUUID(), "{\"orderId\":\"" + marker + "\",\"trackingNumber\":\"PN-MARKER\"}");
        awaitStatus(marker, markerStatus);
    }

    private String placeOrder(String token) {
        String productId = product("Thing", 10_000, 10);
        add(token, productId, 1);
        ResponseEntity<String> response = checkout(token, UUID.randomUUID(), address());
        assertThat(response.getStatusCode().value()).as(response.getBody()).isEqualTo(201);
        return body(response).path("order").path("id").asString();
    }

    private static String product(String name, long price, int stock) {
        String id = "p-" + UUID.randomUUID().toString().substring(0, 8);
        FAKES.product(id, name, price, stock);
        return id;
    }

    private ResponseEntity<String> add(String token, String productId, int quantity) {
        return call(HttpMethod.POST, "/v1/cart/items", token, Map.of("productId", productId, "quantity", quantity));
    }

    private ResponseEntity<String> checkout(String token, UUID key, Map<String, Object> address) {
        return checkout(token, key, address, RETURN_URL);
    }

    private ResponseEntity<String> checkout(String token, UUID key, Map<String, Object> address, String returnUrl) {
        return call(HttpMethod.POST, "/v1/checkout", token, Map.of("shippingAddress", address, "returnUrl", returnUrl),
                Map.of("Idempotency-Key", key.toString()));
    }

    private static Map<String, Object> address() {
        return Map.of("fullName", "Anna Andersson", "street", "Storgatan 1", "postalCode", "114 55",
                "city", "Stockholm", "country", "SE", "email", "anna@example.com");
    }

    private ResponseEntity<String> call(HttpMethod method, String path, String token, Object body) {
        return call(method, path, token, body, Map.of());
    }

    private ResponseEntity<String> call(HttpMethod method, String path, String token, Object body,
            Map<String, String> headers) {
        RestClient.RequestBodySpec request = RestClient.create("http://127.0.0.1:" + httpPort).method(method).uri(path);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        headers.forEach(request::header);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(body));
        }
        return request.retrieve().onStatus(HttpStatusCode::isError, (req, res) -> { }).toEntity(String.class);
    }

    private JsonNode body(ResponseEntity<String> response) {
        return json.readTree(response.getBody());
    }

    private String status(String orderId) {
        return jdbc.queryForObject("select status from orders where id = ?::uuid", String.class, orderId);
    }

    private String outbox(String topic, String key) {
        return jdbc.queryForObject("select payload::text from platform.outbox where topic = ? and message_key = ?",
                String.class, topic, key);
    }

    private void awaitStatus(String orderId, String expected) {
        await(() -> expected.equals(status(orderId)), "order " + orderId + " " + expected);
    }

    private static void send(String topic, String key, UUID eventId, String payload) {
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
