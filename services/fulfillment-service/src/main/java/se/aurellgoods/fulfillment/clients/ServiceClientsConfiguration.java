package se.aurellgoods.fulfillment.clients;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import se.aurellgoods.fulfillment.FulfillmentProperties;
import se.aurellgoods.platform.clients.ServiceRestClients;

/**
 * Clients for order-service (REST) and catalog-service (GraphQL). Both carry fulfillment-service's own token from
 * platform-starter, with scopes orders.read and catalog.read (ADR 0006). Read timeout: platform.service-client.read-timeout.
 */
@Configuration(proxyBeanMethods = false)
class ServiceClientsConfiguration {

    @Bean
    RestClient orderRestClient(FulfillmentProperties properties, ServiceRestClients clients) {
        return clients.create(properties.orderServiceUrl());
    }

    @Bean
    RestClient catalogRestClient(FulfillmentProperties properties, ServiceRestClients clients) {
        return clients.create(properties.catalogGraphqlUrl());
    }
}
