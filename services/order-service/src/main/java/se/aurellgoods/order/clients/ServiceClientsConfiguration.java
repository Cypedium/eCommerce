package se.aurellgoods.order.clients;

import java.util.List;

import io.grpc.ManagedChannel;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.ChannelBuilderOptions;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.grpc.client.interceptor.security.BearerTokenAuthenticationInterceptor;
import org.springframework.web.client.RestClient;

import se.aurellgoods.contracts.inventory.v1.InventoryServiceGrpc;
import se.aurellgoods.order.OrderProperties;
import se.aurellgoods.platform.clients.ServiceRestClients;
import se.aurellgoods.platform.clients.ServiceToken;

/**
 * Clients for the two services order-service calls while the shopper waits: catalog-service (GraphQL, ADR 0004)
 * and inventory-service (gRPC, CLAUDE.md §5). Both carry order-service's own token from platform-starter, never the
 * shopper's. Timeouts: platform-starter's defaults (2 s connect, 3 s read) and the channel's deadline.
 */
@Configuration(proxyBeanMethods = false)
class ServiceClientsConfiguration {

    @Bean
    RestClient catalogRestClient(OrderProperties properties, ServiceRestClients clients) {
        return clients.create(properties.catalogGraphqlUrl());
    }

    /**
     * Channel "inventory": target from spring.grpc.client.channel.inventory.*. The channel factory shuts it down, so the
     * bean has no destroy method of its own.
     */
    @Bean(destroyMethod = "")
    ManagedChannel inventoryChannel(GrpcChannelFactory channels, ServiceToken token) {
        return channels.createChannel("inventory", ChannelBuilderOptions.defaults()
                .withInterceptors(List.of(new BearerTokenAuthenticationInterceptor(token::value))));
    }

    @Bean
    InventoryServiceGrpc.InventoryServiceBlockingStub inventoryStub(ManagedChannel inventoryChannel) {
        return InventoryServiceGrpc.newBlockingStub(inventoryChannel);
    }

    @Bean
    InventoryChannelWarmUp inventoryChannelWarmUp(ManagedChannel inventoryChannel, ServiceToken token) {
        return new InventoryChannelWarmUp(inventoryChannel, token);
    }
}
