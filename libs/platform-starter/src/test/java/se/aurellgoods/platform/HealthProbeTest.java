package se.aurellgoods.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import se.aurellgoods.platform.testapp.TestApplication;
import se.aurellgoods.platform.testapp.TestIssuer;

/** Health probes skip the token only on the separate, cluster-internal management port. */
@SpringBootTest(classes = TestApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "management.endpoint.health.probes.enabled=true"
})
class HealthProbeTest {

    private static final TestIssuer ISSUER = new TestIssuer();

    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int serverPort;

    @Value("${local.management.port}")
    private int managementPort;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("platform.security.issuer-uri", ISSUER::issuer);
    }

    @AfterAll
    static void stopIssuer() {
        ISSUER.close();
    }

    @Test
    void healthAndProbesNeedNoTokenOnManagementPort() throws Exception {
        assertThat(status(managementPort, "/actuator/health")).isEqualTo(200);
        assertThat(status(managementPort, "/actuator/health/liveness")).isEqualTo(200);
        assertThat(status(managementPort, "/actuator/health/readiness")).isEqualTo(200);
    }

    @Test
    void otherManagementEndpointsStillNeedToken() throws Exception {
        assertThat(status(managementPort, "/actuator")).isEqualTo(401);
    }

    @Test
    void applicationPortStillNeedsToken() throws Exception {
        assertThat(status(serverPort, "/test/me")).isEqualTo(401);
        assertThat(status(serverPort, "/actuator/health")).isIn(401, 404);
    }

    private int status(int port, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
