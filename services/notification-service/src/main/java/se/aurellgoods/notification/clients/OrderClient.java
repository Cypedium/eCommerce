package se.aurellgoods.notification.clients;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import se.aurellgoods.notification.NotificationProperties;
import se.aurellgoods.platform.clients.ServiceRestClients;

/**
 * Reads one order from order-service's {@code GET /v1/admin/orders/{orderId}} with notification-service's own token
 * (scope orders.read). Only the fields an email needs are kept. The address and email are personal data: never logged.
 */
@Slf4j
@Component
public class OrderClient {

    private final RestClient orders;

    public OrderClient(ServiceRestClients clients, NotificationProperties properties) {
        this.orders = clients.create(properties.orderServiceUrl());
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Order(String number, String status, String customerEmail, List<Line> lines, Money total,
            Address shippingAddress) {

        /** Whether every field an email shows is there. */
        public boolean complete() {
            return Stream.of(number, customerEmail, lines, total, shippingAddress).allMatch(field -> field != null)
                    && !customerEmail.isBlank() && total.currency() != null
                    && lines.stream().allMatch(line -> line.name() != null && line.unitPrice() != null
                            && line.unitPrice().currency() != null)
                    && Stream.of(shippingAddress.fullName(), shippingAddress.street(), shippingAddress.postalCode(),
                            shippingAddress.city()).allMatch(field -> field != null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Line(String name, int quantity, Money unitPrice) {
    }

    /** {@code amount} is in minor units (öre). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Money(long amount, String currency) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Address(String fullName, String street, String postalCode, String city) {
    }

    /** Empty if order-service does not know the order. */
    public Optional<Order> order(UUID orderId) {
        try {
            return orders.get()
                    .uri("/v1/admin/orders/{orderId}", orderId)
                    .accept(MediaType.APPLICATION_JSON)
                    .exchange((request, response) -> {
                        if (response.getStatusCode().value() == 404) {
                            return Optional.<Order>empty();
                        }
                        if (!response.getStatusCode().is2xxSuccessful()) {
                            log.warn("order-service answered {}", response.getStatusCode().value());
                            throw new DependencyUnavailableException("order-service", null);
                        }
                        return Optional.ofNullable(response.bodyTo(Order.class));
                    });
        } catch (RestClientException | IllegalStateException e) {
            log.warn("order-service call failed: {}", e.getClass().getSimpleName());
            throw new DependencyUnavailableException("order-service", e);
        }
    }
}
