package se.aurellgoods.order;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param cartTtl            how long an untouched cart is kept in Redis
 * @param maxCartLines       most distinct products in one cart
 * @param sagaTimeout        an order waiting this long for payment is cancelled (CLAUDE.md §6: 15 minutes)
 * @param returnUrlOrigins   the only origins the payment page may send the shopper back to (no open redirect)
 * @param catalogGraphqlUrl  catalog-service's GraphQL endpoint
 */
@ConfigurationProperties("order")
public record OrderProperties(
        @DefaultValue("30d") Duration cartTtl,
        @DefaultValue("50") int maxCartLines,
        @DefaultValue("15m") Duration sagaTimeout,
        @DefaultValue("http://localhost:3000") List<URI> returnUrlOrigins,
        @DefaultValue("http://localhost:8101/graphql") URI catalogGraphqlUrl) {
}
