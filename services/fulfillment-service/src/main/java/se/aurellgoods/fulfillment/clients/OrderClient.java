package se.aurellgoods.fulfillment.clients;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Reads one order from order-service's {@code GET /v1/admin/orders/{orderId}} with fulfillment-service's own token
 * (scope orders.read). Only the fields a pick job and a label need are kept. The address is personal data: never logged.
 */
@Slf4j
@Component
public class OrderClient {

    private final RestClient orders;

    public OrderClient(@Qualifier("orderRestClient") RestClient orders) {
        this.orders = orders;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Order(String id, String number, String status, List<Line> lines, Address shippingAddress) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Line(String productId, String name, int quantity) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Address(String fullName, String street, String postalCode, String city, String country, String email,
            String phone) {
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
