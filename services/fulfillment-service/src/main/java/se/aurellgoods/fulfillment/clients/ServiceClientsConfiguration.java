package se.aurellgoods.fulfillment.clients;

import java.net.URI;
import java.time.Duration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.client.RestClient;

import se.aurellgoods.fulfillment.FulfillmentProperties;

/**
 * Clients for order-service (REST) and catalog-service (GraphQL). Both carry fulfillment-service's own token with
 * scopes orders.read and catalog.read (ADR 0006).
 */
@Configuration(proxyBeanMethods = false)
class ServiceClientsConfiguration {

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(5);

    /** Works outside a web request (RabbitMQ listeners). */
    @Bean
    OAuth2AuthorizedClientManager serviceTokenManager(ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService authorizedClients) {
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder().clientCredentials().build());
        return manager;
    }

    @Bean
    ServiceToken serviceToken(OAuth2AuthorizedClientManager serviceTokenManager) {
        return new ServiceToken(serviceTokenManager);
    }

    @Bean
    RestClient orderRestClient(FulfillmentProperties properties, ServiceToken token) {
        return client(properties.orderServiceUrl(), token);
    }

    @Bean
    RestClient catalogRestClient(FulfillmentProperties properties, ServiceToken token) {
        return client(properties.catalogGraphqlUrl(), token);
    }

    private static RestClient client(URI baseUrl, ServiceToken token) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
        requestFactory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder()
                .baseUrl(baseUrl.toString())
                .requestFactory(requestFactory)
                .requestInterceptor((request, body, execution) -> {
                    request.getHeaders().set(HttpHeaders.AUTHORIZATION, "Bearer " + token.value());
                    return execution.execute(request, body);
                })
                .build();
    }
}
