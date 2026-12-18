package se.aurellgoods.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import se.aurellgoods.platform.testapp.TestApplication;
import se.aurellgoods.platform.testapp.TestIssuer;

/** Runs a real server with the starter and calls it over HTTP with real signed tokens. */
@SpringBootTest(classes = TestApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
class PlatformStarterTest {

    private static final TestIssuer ISSUER = new TestIssuer();
    private static final String PROBLEM_JSON = "application/problem+json";

    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("platform.security.issuer-uri", ISSUER::issuer);
        registry.add("platform.security.public-paths", () -> "/test/public/**");
    }

    @AfterAll
    static void stopIssuer() {
        ISSUER.close();
    }

    @Test
    void requestsRunOnVirtualThreads() throws Exception {
        HttpResponse<String> response = get("/test/thread", ISSUER.token("anna", List.of("customer")));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{\"virtual\":true}");
    }

    @Test
    void missingTokenIs401ProblemWithBearerChallenge() throws Exception {
        HttpResponse<String> response = get("/test/me", null);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).startsWith(PROBLEM_JSON));
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(v -> assertThat(v).startsWith("Bearer"));
        assertThat(response.body()).contains("\"status\":401", "A valid bearer token is required.");
    }

    @Test
    void publicPathsNeedNoTokenButEverythingElseDoes() throws Exception {
        HttpResponse<String> hook = post("/test/public/hook", null, "{}");
        assertThat(hook.statusCode()).isEqualTo(200);
        assertThat(hook.body()).isEqualTo("received");
        assertThat(post("/test/items", null, "{\"name\":\"x\",\"quantity\":1}").statusCode()).isEqualTo(401);
    }

    @Test
    void malformedTokenIs401() throws Exception {
        HttpResponse<String> response = get("/test/me", "not-a-jwt");

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(v -> assertThat(v).contains("invalid_token"));
        assertThat(response.body()).doesNotContain("not-a-jwt");
    }

    @Test
    void tokenForAnotherAudienceIs401() throws Exception {
        String token = ISSUER.token("anna", List.of("customer"), claims -> claims.audience("other-api"));

        assertThat(get("/test/me", token).statusCode()).isEqualTo(401);
    }

    @Test
    void tokenFromAnotherIssuerIs401() throws Exception {
        String token = ISSUER.token("anna", List.of("customer"), claims -> claims.issuer("http://evil.example/realms/shop"));

        assertThat(get("/test/me", token).statusCode()).isEqualTo(401);
    }

    @Test
    void expiredTokenIs401() throws Exception {
        Instant past = Instant.now().minusSeconds(600);
        String token = ISSUER.token("anna", List.of("customer"),
                claims -> claims.issueTime(Date.from(past.minusSeconds(300))).expirationTime(Date.from(past)));

        assertThat(get("/test/me", token).statusCode()).isEqualTo(401);
    }

    @Test
    void tokenSignedByUnknownKeyIs401() throws Exception {
        assertThat(get("/test/me", ISSUER.tokenSignedByUnknownKey("anna")).statusCode()).isEqualTo(401);
    }

    @Test
    void validTokenMapsSubjectRolesAndScopes() throws Exception {
        HttpResponse<String> response = get("/test/me", ISSUER.token("anna", List.of("customer")));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"name\":\"anna\"", "ROLE_customer", "SCOPE_openid", "SCOPE_profile");
        assertThat(response.headers().firstValue("Set-Cookie")).as("stateless: no session cookie").isEmpty();
    }

    @Test
    void wrongRoleIs403Problem() throws Exception {
        HttpResponse<String> response = get("/test/admin", ISSUER.token("anna", List.of("customer")));

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).startsWith(PROBLEM_JSON));
        assertThat(response.body()).contains("\"status\":403");
    }

    @Test
    void rightRoleIsAllowed() throws Exception {
        HttpResponse<String> response = get("/test/admin", ISSUER.token("admin", List.of("admin")));

        assertThat(response.statusCode()).isEqualTo(200);
    }

    @Test
    void invalidBodyIs400WithFieldErrorsAndNoEchoedValues() throws Exception {
        HttpResponse<String> response = post("/test/items", ISSUER.token("admin", List.of("admin")),
                "{\"name\":\"  \",\"quantity\":-7}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).startsWith(PROBLEM_JSON));
        assertThat(response.body()).contains("\"field\":\"name\"", "\"field\":\"quantity\"", "The request has invalid fields.");
        assertThat(response.body()).doesNotContain("-7");
    }

    @Test
    void validBodyIsAccepted() throws Exception {
        HttpResponse<String> response = post("/test/items", ISSUER.token("admin", List.of("admin")),
                "{\"name\":\"Mug\",\"quantity\":2}");

        assertThat(response.statusCode()).isEqualTo(201);
    }

    @Test
    void unexpectedErrorIs500WithoutInternals() throws Exception {
        HttpResponse<String> response = get("/test/boom", ISSUER.token("anna", List.of("customer")));

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).contains("An unexpected error occurred.").doesNotContain("hunter2", "IllegalState");
    }

    @Test
    void unknownPathIs404Problem() throws Exception {
        HttpResponse<String> response = get("/test/missing", ISSUER.token("anna", List.of("customer")));

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).startsWith(PROBLEM_JSON));
    }

    @Test
    void healthOnApplicationPortNeedsToken() throws Exception {
        assertThat(get("/actuator/health", null).statusCode()).isEqualTo(401);
        assertThat(get("/actuator/health", ISSUER.token("anna", List.of("customer"))).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> get(String path, String token) throws IOException, InterruptedException {
        return send(request(path, token).GET());
    }

    private HttpResponse<String> post(String path, String token, String json) throws IOException, InterruptedException {
        return send(request(path, token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)));
    }

    private HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder;
    }

    private HttpResponse<String> send(HttpRequest.Builder builder) throws IOException, InterruptedException {
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
