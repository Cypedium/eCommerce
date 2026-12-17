package se.aurellgoods.order.clients;

import java.time.Duration;
import java.util.List;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.ChannelBuilderOptions;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.grpc.client.interceptor.security.BearerTokenAuthenticationInterceptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.client.RestClient;

import se.aurellgoods.contracts.inventory.v1.InventoryServiceGrpc;
import se.aurellgoods.order.OrderProperties;

/**
 * Clients for the two services order-service calls while the shopper waits: catalog-service (GraphQL, ADR 0004)
 * and inventory-service (gRPC, CLAUDE.md §5). Both carry order-service's own token, never the shopper's.
 */
@Configuration(proxyBeanMethods = false)
class ServiceClientsConfiguration {

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(3);

    /** Works outside a web request too (Kafka listeners, the saga timeout job). */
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
    RestClient catalogRestClient(OrderProperties properties, ServiceToken token) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
        requestFactory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder()
                .baseUrl(properties.catalogGraphqlUrl().toString())
                .requestFactory(requestFactory)
                .requestInterceptor((request, body, execution) -> {
                    request.getHeaders().set(HttpHeaders.AUTHORIZATION, "Bearer " + token.value());
                    return execution.execute(request, body);
                })
                .build();
    }

    /** Channel "inventory": target and deadline from spring.grpc.client.channel.inventory.*. */
    @Bean
    InventoryServiceGrpc.InventoryServiceBlockingStub inventoryStub(GrpcChannelFactory channels, ServiceToken token) {
        var channel = channels.createChannel("inventory", ChannelBuilderOptions.defaults()
                .withInterceptors(List.of(new BearerTokenAuthenticationInterceptor(token::value))));
        return InventoryServiceGrpc.newBlockingStub(channel);
    }
}
