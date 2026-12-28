package se.aurellgoods.order.catalog;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import se.aurellgoods.order.clients.DependencyUnavailableException;

/**
 * Reads products from catalog-service's GraphQL API (libs/contracts/graphql/catalog.graphqls) with order-service's
 * own token. Prices always come from here, never from the shopper's browser (ADR 0004).
 */
@Slf4j
@Component
public class CatalogClient {

    static final int MAX_IDS = 200;
    static final String QUERY = """
            query OrderProducts($ids: [ID!]!) {
              productsByIds(ids: $ids) { id slug name price { amount currency } stockAvailable }
            }""";

    private final RestClient catalog;

    public CatalogClient(@Qualifier("catalogRestClient") RestClient catalog) {
        this.catalog = catalog;
    }

    record GraphQlRequest(String query, Map<String, Object> variables) {
    }

    record GraphQlResponse(Data data, List<Map<String, Object>> errors) {
    }

    record Data(List<Product> productsByIds) {
    }

    /** The products that exist, by ID. Unknown IDs are simply missing from the map. */
    public Map<String, Product> productsByIds(Collection<String> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        if (ids.size() > MAX_IDS) {
            throw new IllegalArgumentException("At most " + MAX_IDS + " products per lookup");
        }
        GraphQlResponse response;
        try {
            response = catalog.post()
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(new GraphQlRequest(QUERY, Map.of("ids", List.copyOf(ids))))
                    .retrieve()
                    .body(GraphQlResponse.class);
        } catch (RestClientException | OAuth2AuthorizationException | IllegalStateException e) {
            // The last two: the identity provider gave us no token for the call.
            log.warn("catalog-service call failed: {}", e.getClass().getSimpleName());
            throw new DependencyUnavailableException("catalog-service", e);
        }
        if (response == null || response.data() == null || response.data().productsByIds() == null
                || (response.errors() != null && !response.errors().isEmpty())) {
            log.warn("catalog-service answered without products ({} errors)",
                    response == null || response.errors() == null ? 0 : response.errors().size());
            throw new DependencyUnavailableException("catalog-service", null);
        }
        Map<String, Product> byId = new LinkedHashMap<>();
        response.data().productsByIds().forEach(product -> byId.put(product.id(), product));
        return byId;
    }
}
