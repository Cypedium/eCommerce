package se.aurellgoods.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import graphql.introspection.IntrospectionQuery;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
 * The whole service against real Postgres and Kafka: V1 schema plus the demo seed (Hibernate validates the mapping at
 * startup), GraphQL over HTTP with customer, admin and service tokens, and inventory.stock-changed events.
 */
// DirtiesContext closes the app (Kafka consumer, pools) before the next test class uses the shared containers.
@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "spring.flyway.locations=classpath:db/migration,classpath:db/seed",
        "management.server.port=0"
})
class CatalogServiceIT {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = Containers.postgres();

    @ServiceConnection
    static final KafkaContainer KAFKA = Containers.kafka();

    static {
        Containers.start(POSTGRES, KAFKA);
    }

    private static final String TOPIC = "inventory.stock-changed";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private static final String PRODUCT_FIELDS = """
            id slug sku name description stockAvailable
            price { amount currency } compareAtPrice { amount currency }
            images { url alt credit { creator license licenseUrl sourceUrl } }
            attributes { name value } categories { id slug name } version
            """;

    @Autowired
    private JsonMapper json;

    @Value("${local.server.port}")
    private int port;

    @Value("${local.management.port}")
    private int managementPort;

    /** Stand-in for Keycloak: fixed tokens, mapped by the platform-starter's real role/scope converter. */
    @TestConfiguration
    static class Tokens {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> switch (token) {
                case "admin" -> jwt(token, "admin-1", List.of("admin"), null);
                case "customer" -> jwt(token, "anna", List.of("customer"), null);
                case "service" -> jwt(token, "storefront-web", List.of(), "catalog.read");
                default -> throw new BadJwtException("invalid token");
            };
        }

        private static Jwt jwt(String token, String sub, List<String> roles, String scope) {
            Jwt.Builder builder = Jwt.withTokenValue(token).header("alg", "RS256").subject(sub)
                    .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).claim("roles", roles);
            return scope == null ? builder.build() : builder.claim("scope", scope).build();
        }
    }

    /** One partition, so events for different products are consumed in send order and a marker proves progress. */
    @BeforeAll
    static void createTopic() throws Exception {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(TOPIC, 1, (short) 1))).all().get();
        }
    }

    // ---- security ----

    @Test
    void missingOrInvalidTokenIs401() {
        assertThat(post(null, "{ categories { id } }", Map.of()).getStatusCode().value()).isEqualTo(401);
        assertThat(post("forged", "{ categories { id } }", Map.of()).getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void healthProbesAreOpenOnManagementPortOnly() {
        RestClient management = RestClient.create("http://127.0.0.1:" + managementPort);
        assertThat(management.get().uri("/actuator/health/readiness").retrieve().toBodilessEntity().getStatusCode().value())
                .isEqualTo(200);
    }

    // ---- query limits ----

    @Test
    void aQueryThatRepeatsAProductListManyTimesIsRefused() {
        String aliases = IntStream.range(0, 8).mapToObj(i -> "a" + i + ": products(first: 200) { id }")
                .collect(Collectors.joining(" "));

        ResponseEntity<String> response = post("customer", "{ " + aliases + " }", Map.of());

        assertThat(classification(firstError(response))).isEqualTo("ExecutionAborted");
        assertThat(json.readTree(response.getBody()).path("data").path("a0").isMissingNode()).as("nothing ran").isTrue();
    }

    @Test
    void repeatingFieldsInsideAProductListIsRefusedToo() {
        String aliases = IntStream.range(0, 200).mapToObj(i -> "d" + i + ": description").collect(Collectors.joining(" "));

        assertThat(classification(firstError(post("customer", "{ products(first: 200) { " + aliases + " } }", Map.of()))))
                .isEqualTo("ExecutionAborted");
    }

    @Test
    void aFewFullReadsAndIntrospectionStayWithinTheLimit() {
        String full = "(slug: \"cast-iron-pan-28\") { " + PRODUCT_FIELDS + " }";
        assertThat(data("customer", "{ a: product" + full + " b: product" + full + " categories { id slug name } }", Map.of())
                .get("b").get("id").asString()).isEqualTo("prod-1001");
        assertThat(data("customer", IntrospectionQuery.INTROSPECTION_QUERY, Map.of()).get("__schema").isObject()).isTrue();
    }

    // ---- queries ----

    @Test
    void serviceTokenReadsTheSeededCatalog() {
        JsonNode data = data("service", "query Products($first: Int) { products(first: $first) { id } }", Map.of("first", 200));

        assertThat(data.get("products").findValuesAsString("id"))
                .as("all 130 seeded products (other tests may add more)")
                .hasSizeGreaterThanOrEqualTo(130).contains("prod-1001", "prod-1005", "prod-2096");
        assertThat(data("service", "{ products { id } }", Map.of()).get("products").size())
                .as("contract default first = 50").isEqualTo(50);
    }

    @Test
    void productBySlugHasSalePriceCreditsCategoriesAndStock() {
        JsonNode product = data("customer", "query Product($slug: String!) { product(slug: $slug) { " + PRODUCT_FIELDS + " } }",
                Map.of("slug", "cast-iron-pan-28")).get("product");

        assertThat(product.get("id").asString()).isEqualTo("prod-1001");
        assertThat(product.get("price").get("amount").asInt()).as("699 kr less 25%, whole kronor").isEqualTo(52400);
        assertThat(product.get("compareAtPrice").get("amount").asInt()).isEqualTo(69900);
        assertThat(product.get("price").get("currency").asString()).isEqualTo("SEK");
        assertThat(product.get("stockAvailable").asInt()).isEqualTo(25);
        assertThat(product.get("categories").get(0).get("slug").asString()).isEqualTo("kitchen");
        assertThat(product.get("attributes").get(0).get("name").asString()).isEqualTo("Diameter");
        JsonNode image = product.get("images").get(0);
        assertThat(image.get("url").asString()).startsWith("https://api.openverse.org/");
        assertThat(image.get("credit").get("license").asString()).isEqualTo("CC BY 2.0");
    }

    @Test
    void productWithoutSaleHasNoCompareAtPrice() {
        JsonNode products = data("customer", "{ products(first: 200) { price { amount } compareAtPrice { amount } } }", Map.of())
                .get("products");

        long onSale = 0;
        for (JsonNode product : products) {
            if (product.get("compareAtPrice").isNull()) {
                continue;
            }
            onSale++;
            assertThat(product.get("price").get("amount").asInt()).isLessThan(product.get("compareAtPrice").get("amount").asInt());
        }
        assertThat(onSale).as("half the seed is on sale").isEqualTo(65);
    }

    @Test
    void unknownSlugIsNull() {
        assertThat(data("customer", "{ product(slug: \"no-such-thing\") { id } }", Map.of()).get("product").isNull()).isTrue();
    }

    @Test
    void categoryFilterAndCategories() {
        JsonNode kitchen = data("customer", "{ products(categorySlug: \"kitchen\", first: 200) { categories { slug } } }", Map.of())
                .get("products");
        assertThat(kitchen.size()).isPositive().isLessThan(130);
        for (JsonNode product : kitchen) {
            assertThat(product.get("categories").findValuesAsString("slug")).contains("kitchen");
        }

        assertThat(data("customer", "{ categories { slug } }", Map.of()).get("categories").findValuesAsString("slug"))
                .containsExactly("home", "kitchen", "outdoor");
    }

    @Test
    void productsByIdsKeepsRequestedOrderAndSkipsUnknown() {
        JsonNode products = data("customer", "query Ids($ids: [ID!]!) { productsByIds(ids: $ids) { id } }",
                Map.of("ids", List.of("prod-1003", "prod-404", "prod-1001"))).get("productsByIds");

        assertThat(products.findValuesAsString("id")).containsExactly("prod-1003", "prod-1001");
    }

    // ---- mutations ----

    // ---- productPage ----

    private static final String PAGE = """
            query Page($category: String, $first: Int, $after: String) {
              productPage(categorySlug: $category, first: $first, after: $after) {
                edges { cursor node { id categories { slug } } }
                pageInfo { hasNextPage endCursor }
              }
            }
            """;

    private JsonNode page(String category, Integer first, String after) {
        Map<String, Object> variables = new java.util.HashMap<>();
        variables.put("category", category);
        variables.put("first", first);
        variables.put("after", after);
        return data("customer", PAGE, variables).get("productPage");
    }

    /** Follows endCursor until the last page; returns the product ids in the order received. */
    private List<String> allPages(String category, int first) {
        List<String> ids = new java.util.ArrayList<>();
        String after = null;
        for (int pages = 0; pages < 50; pages++) {
            JsonNode page = page(category, first, after);
            JsonNode edges = page.get("edges");
            edges.forEach(edge -> ids.add(edge.get("node").get("id").asString()));
            JsonNode info = page.get("pageInfo");
            if (!info.get("hasNextPage").asBoolean()) {
                return ids;
            }
            assertThat(edges.size()).as("a page before the last is full").isEqualTo(first);
            assertThat(info.get("endCursor").asString()).isEqualTo(edges.get(edges.size() - 1).get("cursor").asString());
            after = info.get("endCursor").asString();
        }
        throw new AssertionError("more than 50 pages");
    }

    @Test
    void pagesCoverTheCatalogInOrderWithoutGapsOrRepeats() {
        List<String> expected = data("customer", "{ products(first: 200) { id } }", Map.of()).get("products").findValuesAsString("id");

        assertThat(allPages(null, 50)).as("same order as products").containsExactlyElementsOf(expected);
        assertThat(page(null, null, null).get("edges").size()).as("contract default first = 50").isEqualTo(50);
    }

    @Test
    void pagesFilterByCategory() {
        List<String> expected = data("customer", "{ products(categorySlug: \"outdoor\", first: 200) { id } }", Map.of())
                .get("products").findValuesAsString("id");

        assertThat(expected).hasSizeGreaterThan(7);
        assertThat(allPages("outdoor", 7)).containsExactlyElementsOf(expected);
    }

    @Test
    void cursorStaysValidWhenProductsAreAdded() {
        JsonNode first = page(null, 2, null);
        String after = first.get("pageInfo").get("endCursor").asString();
        data("admin", CREATE, Map.of("input", input("paging-mug", "PAGING-1")));

        List<String> expected = data("customer", "{ products(first: 4) { id } }", Map.of()).get("products").findValuesAsString("id");
        assertThat(page(null, 2, after).get("edges").findValuesAsString("id")).containsExactlyElementsOf(expected.subList(2, 4));
    }

    @Test
    void lastPageAndEmptyPageHaveNoNextPage() {
        List<String> all = allPages(null, 200);
        String afterLast = page(null, 200, null).get("edges").get(all.size() - 1).get("cursor").asString();

        JsonNode empty = page(null, 10, afterLast);
        assertThat(empty.get("edges").size()).isZero();
        assertThat(empty.get("pageInfo").get("hasNextPage").asBoolean()).isFalse();
        assertThat(empty.get("pageInfo").get("endCursor").isNull()).isTrue();
    }

    @Test
    void badCursorOrPageSizeIsRejectedWithoutEchoingIt() {
        JsonNode badCursor = firstError(post("customer", PAGE, Map.of("after", "bm90LWEtY3Vyc29y")));
        assertThat(classification(badCursor)).isEqualTo("BAD_REQUEST");
        assertThat(badCursor.get("message").asString()).isEqualTo("Invalid cursor");
        assertThat(badCursor.toString()).doesNotContain("bm90LWEtY3Vyc29y");

        for (int first : new int[] {0, 201}) {
            JsonNode badSize = firstError(post("customer", PAGE, Map.of("first", first)));
            assertThat(classification(badSize)).isEqualTo("BAD_REQUEST");
            assertThat(badSize.get("message").asString()).isEqualTo("first must be from 1 to 200");
        }
    }

    @Test
    void customerCannotCreateProducts() {
        JsonNode error = firstError(post("customer", CREATE, Map.of("input", input("forbidden-mug", "FORBIDDEN-1"))));

        assertThat(classification(error)).isEqualTo("FORBIDDEN");
    }

    @Test
    void onlyAdminsCanUpdateProducts() {
        for (String token : new String[] {"customer", "service"}) {
            JsonNode error = firstError(post(token, UPDATE, Map.of("id", "prod-1001", "input", input("hijacked-pan", "HIJACK-1"))));
            assertThat(classification(error)).as(token).isEqualTo("FORBIDDEN");
        }
        assertThat(data("customer", "{ productsByIds(ids: [\"prod-1001\"]) { slug } }", Map.of())
                .get("productsByIds").findValuesAsString("slug")).containsExactly("cast-iron-pan-28");
    }

    @Test
    void adminCreatesThenUpdatesProduct() {
        String slug = "test-mug-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode created = data("admin", CREATE, Map.of("input", input(slug, "TEST-" + slug.substring(9).toUpperCase())))
                .get("createProduct");

        String id = created.get("id").asString();
        assertThat(id).startsWith("prod-");
        assertThat(created.get("price").get("amount").asInt()).isEqualTo(19900);
        assertThat(created.get("compareAtPrice").isNull()).isTrue();
        assertThat(created.get("stockAvailable").asInt()).isZero();
        assertThat(created.get("images").get(0).get("credit").isNull()).isTrue();

        Map<String, Object> changed = new java.util.HashMap<>(input(slug, "TEST-" + slug.substring(9).toUpperCase()));
        changed.put("name", "Renamed mug");
        changed.put("priceAmount", 24900);
        JsonNode updated = data("admin", UPDATE, Map.of("id", id, "input", changed)).get("updateProduct");

        assertThat(updated.get("name").asString()).isEqualTo("Renamed mug");
        assertThat(updated.get("price").get("amount").asInt()).isEqualTo(24900);
        assertThat(data("customer", "query Product($slug: String!) { product(slug: $slug) { name } }", Map.of("slug", slug))
                .get("product").get("name").asString()).isEqualTo("Renamed mug");
    }

    @Test
    void anEditOfAnOlderVersionIsRefused() {
        JsonNode opened = data("admin", CREATE, Map.of("input", input("version-mug", "VERSION-1"))).get("createProduct");
        String id = opened.get("id").asString();
        int version = opened.get("version").asInt();
        Map<String, Object> newPrice = new java.util.HashMap<>(input("version-mug", "VERSION-1"));
        newPrice.put("priceAmount", 29900);

        send(id, UUID.randomUUID(), "{\"productId\":\"" + id + "\",\"available\":7}", Instant.now());
        awaitStock("version-mug", 7);
        JsonNode first = data("admin", UPDATE, Map.of("id", id, "input", newPrice, "expectedVersion", version))
                .get("updateProduct");
        assertThat(first.get("version").asInt()).as("a stock change is not an edit, a save is").isGreaterThan(version);

        JsonNode error = firstError(post("admin", UPDATE,
                Map.of("id", id, "input", input("version-mug", "VERSION-1"), "expectedVersion", version)));
        assertThat(classification(error)).isEqualTo("BAD_REQUEST");
        assertThat(error.get("message").asString()).contains("someone else changed this product");
        JsonNode stored = data("customer", "query Product($slug: String!) { product(slug: $slug) { price { amount } stockAvailable version } }",
                Map.of("slug", "version-mug")).get("product");
        assertThat(stored.get("price").get("amount").asInt()).isEqualTo(29900);
        assertThat(stored.get("stockAvailable").asInt()).isEqualTo(7);
        assertThat(stored.get("version").asInt()).as("the answer to a save has the stored version")
                .isEqualTo(first.get("version").asInt());

        assertThat(data("admin", UPDATE, Map.of("id", id, "input", newPrice, "expectedVersion", stored.get("version").asInt()))
                .get("updateProduct").get("version").asInt()).isGreaterThan(stored.get("version").asInt());
    }

    @Test
    void ofSimultaneousEditsOnlyOneIsSavedAndTheOthersAreTold() {
        JsonNode opened = data("admin", CREATE, Map.of("input", input("race-mug", "RACE-1"))).get("createProduct");
        Map<String, Object> variables = Map.of("id", opened.get("id").asString(), "input", input("race-mug", "RACE-1"),
                "expectedVersion", opened.get("version").asInt());

        List<CompletableFuture<ResponseEntity<String>>> saves = IntStream.range(0, 6)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> post("admin", UPDATE, variables))).toList();

        List<JsonNode> answers = saves.stream().map(save -> json.readTree(save.join().getBody())).toList();
        assertThat(answers).filteredOn(answer -> answer.path("errors").isMissingNode()).hasSize(1);
        assertThat(answers).filteredOn(answer -> !answer.path("errors").isMissingNode()).hasSize(5)
                .allSatisfy(answer -> assertThat(answer.get("errors").get(0).get("message").asString())
                        .contains("someone else changed this product"));
    }

    @Test
    void updateKeepsSaleDiscountAndStock() {
        send("prod-1005", UUID.randomUUID(), "{\"productId\":\"prod-1005\",\"available\":13}", Instant.now());
        awaitStock("enamel-mug", 13);
        Map<String, Object> input = new java.util.HashMap<>(input("enamel-mug", "KIT-MUG-ENAMEL"));
        input.put("categorySlugs", List.of("kitchen"));
        input.put("priceAmount", 20000);

        JsonNode updated = data("admin", UPDATE, Map.of("id", "prod-1005", "input", input)).get("updateProduct");

        assertThat(updated.get("compareAtPrice").get("amount").asInt()).as("list price changed").isEqualTo(20000);
        assertThat(updated.get("price").get("amount").asInt()).as("discount kept").isLessThan(20000);
        assertThat(updated.get("stockAvailable").asInt()).as("stock kept").isEqualTo(13);
        assertThat(stock("enamel-mug")).isEqualTo(13);
    }

    @Test
    void duplicateSlugIsRejected() {
        JsonNode error = firstError(post("admin", CREATE, Map.of("input", input("cast-iron-pan-28", "NEW-SKU-1"))));

        assertThat(classification(error)).isEqualTo("BAD_REQUEST");
        assertThat(error.get("message").asString()).contains("slug");
    }

    @Test
    void ofSimultaneousCreatesWithOneSlugOnlyOneIsSavedAndTheOthersAreToldWhy() {
        List<CompletableFuture<ResponseEntity<String>>> creates = IntStream.range(0, 6)
                .mapToObj(i -> CompletableFuture.supplyAsync(
                        () -> post("admin", CREATE, Map.of("input", input("same-slug-mug", "SAME-SLUG-" + i))))).toList();

        List<JsonNode> answers = creates.stream().map(create -> json.readTree(create.join().getBody())).toList();
        assertThat(answers).filteredOn(answer -> answer.path("errors").isMissingNode()).hasSize(1);
        assertThat(answers).filteredOn(answer -> !answer.path("errors").isMissingNode()).hasSize(5)
                .allSatisfy(answer -> assertThat(answer.get("errors").get(0).get("message").asString())
                        .contains("slug").contains("already exists"));
    }

    @Test
    void aValueTheDatabaseCannotStoreIsNotReportedAsADuplicate() {
        Map<String, Object> input = new java.util.HashMap<>(input("nul-mug", "NUL-1"));
        input.put("description", "A mug\0for tests.");

        JsonNode error = firstError(post("admin", CREATE, Map.of("input", input)));

        assertThat(classification(error)).isEqualTo("BAD_REQUEST");
        assertThat(error.get("message").asString()).isEqualTo("Invalid input");
    }

    @Test
    void allPhotosAreKeptInOrder() {
        Map<String, Object> input = new java.util.HashMap<>(input("gallery-mug", "GALLERY-1"));
        input.put("images", IntStream.range(0, 3)
                .mapToObj(i -> Map.of("url", "https://example.org/" + i + ".jpg", "alt", "Photo " + i)).toList());

        String id = data("admin", CREATE, Map.of("input", input)).get("createProduct").get("id").asString();
        JsonNode saved = data("admin", UPDATE, Map.of("id", id, "input", input)).get("updateProduct");

        assertThat(saved.get("images").findValuesAsString("alt")).containsExactly("Photo 0", "Photo 1", "Photo 2");
    }

    @Test
    void invalidInputIsRejectedWithoutEchoingValues() {
        Map<String, Object> input = new java.util.HashMap<>(input("Bad Slug!", "sku lower"));
        input.put("priceAmount", -5);
        input.put("images", List.of(Map.of("url", "javascript:alert(1)", "alt", "x")));

        JsonNode error = firstError(post("admin", CREATE, Map.of("input", input)));

        assertThat(classification(error)).isEqualTo("BAD_REQUEST");
        assertThat(error.get("extensions").get("violations").findValuesAsString("field"))
                .contains("input.slug", "input.sku", "input.priceAmount", "input.images[0].url");
        assertThat(error.toString()).doesNotContain("javascript:", "Bad Slug!");
    }

    @Test
    void unknownCategoryIsRejected() {
        Map<String, Object> input = new java.util.HashMap<>(input("ghost-mug", "GHOST-1"));
        input.put("categorySlugs", List.of("ghosts"));

        assertThat(classification(firstError(post("admin", CREATE, Map.of("input", input))))).isEqualTo("BAD_REQUEST");
    }

    @Test
    void updatingUnknownProductIsNotFound() {
        JsonNode error = firstError(post("admin", UPDATE, Map.of("id", "prod-404", "input", input("ghost", "GHOST-2"))));

        assertThat(classification(error)).isEqualTo("NOT_FOUND");
    }

    // ---- inventory.stock-changed ----

    @Test
    void stockChangedEventUpdatesStock() {
        send("prod-1002", UUID.randomUUID(), "{\"productId\":\"prod-1002\",\"available\":7}", Instant.now());

        awaitStock("linen-tea-towels", 7);
    }

    @Test
    void duplicateStaleMalformedAndUnknownEventsAreSkipped() {
        Instant t0 = Instant.now();
        UUID applied = UUID.randomUUID();
        send("prod-1003", applied, "{\"productId\":\"prod-1003\",\"available\":11}", t0);
        awaitStock("trail-thermos-750", 11);

        send("prod-1003", applied, "{\"productId\":\"prod-1003\",\"available\":3}", t0.plusSeconds(5));      // duplicate ID
        send("prod-1003", UUID.randomUUID(), "{\"productId\":\"prod-1003\",\"available\":2}", t0.minusSeconds(5)); // stale
        send("prod-1003", UUID.randomUUID(), "not json", t0.plusSeconds(6));                                   // malformed
        send("prod-1003", UUID.randomUUID(), "{\"productId\":\"prod-1003\",\"available\":-1}", t0.plusSeconds(7)); // breaks contract
        send("prod-404", UUID.randomUUID(), "{\"productId\":\"prod-404\",\"available\":5}", t0.plusSeconds(8));  // unknown product
        send("prod-1004", UUID.randomUUID(), "{\"productId\":\"prod-1004\",\"available\":4}", t0.plusSeconds(9)); // marker

        awaitStock("wool-blanket-grey", 4); // the partition kept moving past every bad event
        assertThat(stock("trail-thermos-750")).isEqualTo(11);
    }

    /** inventory-service's times are one microsecond apart when two changes come at once. */
    @Test
    void ofLevelsWithTheSameTimeTheFirstIsKeptAndOneMicrosecondLaterIsNewer() {
        Instant time = Instant.now().truncatedTo(ChronoUnit.MICROS);
        send("prod-2001", UUID.randomUUID(), "{\"productId\":\"prod-2001\",\"available\":21}", time);
        send("prod-2001", UUID.randomUUID(), "{\"productId\":\"prod-2001\",\"available\":22}", time);
        send("prod-2002", UUID.randomUUID(), "{\"productId\":\"prod-2002\",\"available\":31}", time); // marker
        String equal = slugOf("prod-2001");
        awaitStock(slugOf("prod-2002"), 31);
        assertThat(stock(equal)).isEqualTo(21);

        send("prod-2001", UUID.randomUUID(), "{\"productId\":\"prod-2001\",\"available\":23}", time.plus(1, ChronoUnit.MICROS));
        awaitStock(equal, 23);
    }

    // ---- helpers ----

    private String slugOf(String id) {
        return data("customer", "query Slug($ids: [ID!]!) { productsByIds(ids: $ids) { slug } }", Map.of("ids", List.of(id)))
                .get("productsByIds").get(0).get("slug").asString();
    }

    private static final String CREATE = "mutation Create($input: ProductInput!) { createProduct(input: $input) { "
            + PRODUCT_FIELDS + " } }";
    private static final String UPDATE = "mutation Update($id: ID!, $input: ProductInput!, $expectedVersion: Int) { "
            + "updateProduct(id: $id, input: $input, expectedVersion: $expectedVersion) { "
            + PRODUCT_FIELDS + " } }";

    private static Map<String, Object> input(String slug, String sku) {
        return Map.of("slug", slug, "sku", sku, "name", "Test mug", "description", "A mug for tests.",
                "priceAmount", 19900, "currency", "SEK", "categorySlugs", List.of("kitchen"),
                "images", List.of(Map.of("url", "https://example.org/mug.jpg", "alt", "Test mug")),
                "attributes", List.of(Map.of("name", "Volume", "value", "30 cl")));
    }

    private ResponseEntity<String> post(String token, String query, Map<String, Object> variables) {
        RestClient.RequestBodySpec request = RestClient.create("http://127.0.0.1:" + port).post().uri("/graphql")
                .contentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request.body(Map.of("query", query, "variables", variables)).retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> { })
                .toEntity(String.class);
    }

    private JsonNode data(String token, String query, Map<String, Object> variables) {
        ResponseEntity<String> response = post(token, query, variables);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        JsonNode body = json.readTree(response.getBody());
        assertThat(body.path("errors").isMissingNode()).as("errors: %s", body.path("errors")).isTrue();
        return body.get("data");
    }

    private JsonNode firstError(ResponseEntity<String> response) {
        JsonNode errors = json.readTree(response.getBody()).get("errors");
        assertThat(errors).as("expected a GraphQL error").isNotNull();
        return errors.get(0);
    }

    private static String classification(JsonNode error) {
        return error.get("extensions").get("classification").asString();
    }

    private int stock(String slug) {
        return data("customer", "query Product($slug: String!) { product(slug: $slug) { stockAvailable } }", Map.of("slug", slug))
                .get("product").get("stockAvailable").asInt();
    }

    private void awaitStock(String slug, int expected) {
        await(() -> stock(slug) == expected, "stock of " + slug + " to become " + expected);
    }

    private static void await(Supplier<Boolean> condition, String what) {
        Instant deadline = Instant.now().plus(TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            if (condition.get()) {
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

    private static void send(String key, UUID eventId, String payload, Instant occurredAt) {
        Properties config = new Properties();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            ProducerRecord<String, String> record = new ProducerRecord<>(TOPIC, key, payload);
            record.headers()
                    .add("event-id", eventId.toString().getBytes(StandardCharsets.UTF_8))
                    .add("event-type", "StockChanged".getBytes(StandardCharsets.UTF_8))
                    .add("occurred-at", occurredAt.toString().getBytes(StandardCharsets.UTF_8));
            producer.send(record).get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
