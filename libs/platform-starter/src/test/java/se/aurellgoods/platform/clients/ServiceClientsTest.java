package se.aurellgoods.platform.clients;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.web.client.ResourceAccessException;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

class ServiceClientsTest {

    private static final String REGISTRATION = "spring.security.oauth2.client.registration.";

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OAuth2ClientAutoConfiguration.class,
                    PlatformServiceClientAutoConfiguration.class));

    private HttpServer server;
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ok", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.createContext("/slow", exchange -> {
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.createContext("/token", exchange -> json(exchange, 200,
                "{\"access_token\":\"from-idp\",\"token_type\":\"Bearer\",\"expires_in\":300}"));
        server.createContext("/refused", exchange -> json(exchange, 401, "{\"error\":\"invalid_client\"}"));
        server.start();
    }

    @AfterEach
    void stopServer() {
        release.countDown();
        server.stop(0);
    }

    @Test
    void registrationDefaultsToApplicationName() {
        runner.withPropertyValues(registration("order-service"))
                .withPropertyValues("spring.application.name=order-service")
                .run(context -> {
                    assertThat(context).hasSingleBean(ServiceRestClients.class);
                    assertThat(context.getBean(ServiceToken.class).registrationId()).isEqualTo("order-service");
                });
    }

    @Test
    void registrationCanBeNamed() {
        runner.withPropertyValues(registration("shop-worker"))
                .withPropertyValues("spring.application.name=order-service",
                        "platform.service-client.registration-id=shop-worker")
                .run(context -> assertThat(context.getBean(ServiceToken.class).registrationId()).isEqualTo("shop-worker"));
    }

    @Test
    void failsAtStartupWithoutMatchingRegistration() {
        runner.withPropertyValues(registration("someone-else"))
                .withPropertyValues("spring.application.name=order-service")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("No client registration 'order-service'"));
    }

    @Test
    void backsOffWithoutAnyRegistration() {
        runner.withPropertyValues("spring.application.name=catalog-service")
                .run(context -> assertThat(context).doesNotHaveBean(ServiceToken.class)
                        .doesNotHaveBean(ServiceRestClients.class));
    }

    @Test
    void rejectsZeroTimeouts() {
        assertThatThrownBy(() -> new ServiceClientProperties(null, Duration.ZERO, Duration.ofSeconds(3)))
                .hasMessageContaining("connect-timeout");
        assertThatThrownBy(() -> new ServiceClientProperties(null, Duration.ofSeconds(2), Duration.ZERO))
                .hasMessageContaining("read-timeout");
    }

    @Test
    void sendsTheServiceTokenOnEveryRequest() {
        var clients = new ServiceRestClients(token("abc"), Duration.ofSeconds(2), Duration.ofSeconds(3));

        clients.create(baseUrl()).get().uri("/ok").retrieve().toBodilessEntity();

        assertThat(authorization.get()).isEqualTo("Bearer abc");
    }

    @Test
    void givesUpAfterTheReadTimeout() {
        var clients = new ServiceRestClients(token("abc"), Duration.ofSeconds(2), Duration.ofSeconds(30));

        assertThatThrownBy(() -> clients.create(baseUrl(), Duration.ofMillis(200)).get().uri("/slow").retrieve()
                .toBodilessEntity()).isInstanceOf(ResourceAccessException.class);
    }

    @Test
    void failsClearlyWithoutAToken() {
        var manager = mock(OAuth2AuthorizedClientManager.class);
        var token = new ServiceToken(manager, "order-service");

        assertThatThrownBy(token::value).hasMessage("No access token for order-service");
    }

    @Test
    void fetchesTheTokenFromTheIdentityProvider() {
        withTokenUri("/token").run(context ->
                assertThat(context.getBean(ServiceToken.class).value()).isEqualTo("from-idp"));
    }

    @Test
    void aRefusedTokenRequestKeepsTheProvidersError() {
        withTokenUri("/refused").run(context -> assertThatThrownBy(() -> context.getBean(ServiceToken.class).value())
                .isInstanceOf(OAuth2AuthorizationException.class).hasMessageContaining("invalid_client"));
    }

    @Test
    void givesUpOnAnIdentityProviderThatNeverAnswers() {
        withTokenUri("/slow").withPropertyValues("platform.service-client.read-timeout=200ms").run(context ->
                assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                        assertThatThrownBy(() -> context.getBean(ServiceToken.class).value())
                                .isInstanceOf(OAuth2AuthorizationException.class)
                                .hasRootCauseInstanceOf(java.net.http.HttpTimeoutException.class)));
    }

    private WebApplicationContextRunner withTokenUri(String path) {
        return runner.withPropertyValues(registration("order-service")).withPropertyValues(
                "spring.application.name=order-service", REGISTRATION + "order-service.client-secret=test-secret",
                "spring.security.oauth2.client.provider.identity.token-uri=" + baseUrl() + path);
    }

    private static void json(HttpExchange exchange, int status, String body) throws java.io.IOException {
        exchange.getRequestBody().readAllBytes();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private URI baseUrl() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private static String[] registration(String id) {
        return new String[] {
                REGISTRATION + id + ".provider=identity",
                REGISTRATION + id + ".client-id=" + id,
                REGISTRATION + id + ".authorization-grant-type=client_credentials",
                "spring.security.oauth2.client.provider.identity.token-uri=http://127.0.0.1:1/token"};
    }

    private static ServiceToken token(String value) {
        var registration = ClientRegistration.withRegistrationId("order-service").clientId("order-service")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS).tokenUri("http://127.0.0.1:1/token")
                .build();
        var accessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, value, Instant.now(),
                Instant.now().plusSeconds(300));
        var manager = mock(OAuth2AuthorizedClientManager.class);
        when(manager.authorize(any())).thenReturn(new OAuth2AuthorizedClient(registration, "order-service", accessToken));
        return new ServiceToken(manager, "order-service");
    }
}
