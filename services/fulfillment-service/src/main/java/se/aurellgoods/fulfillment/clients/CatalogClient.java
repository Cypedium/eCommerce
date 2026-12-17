package se.aurellgoods.fulfillment.clients;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Reads SKUs from catalog-service's GraphQL API (libs/contracts/graphql/catalog.graphqls) with the service token. */
@Slf4j
@Component
public class CatalogClient {

    static final String QUERY = """
            query PickSkus($ids: [ID!]!) {
              productsByIds(ids: $ids) { id sku }
            }""";

    private final RestClient catalog;

    public CatalogClient(@Qualifier("catalogRestClient") RestClient catalog) {
        this.catalog = catalog;
    }

    record GraphQlRequest(String query, Map<String, Object> variables) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GraphQlResponse(Data data, List<Map<String, Object>> errors) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Data(List<Product> productsByIds) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Product(String id, String sku) {
    }

    /** SKU by product ID. Products that left the catalog are missing from the map. */
    public Map<String, String> skus(Collection<String> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        GraphQlResponse response;
        try {
            response = catalog.post()
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(new GraphQlRequest(QUERY, Map.of("ids", List.copyOf(productIds))))
                    .retrieve()
                    .body(GraphQlResponse.class);
        } catch (RestClientException | IllegalStateException e) {
            log.warn("catalog-service call failed: {}", e.getClass().getSimpleName());
            throw new DependencyUnavailableException("catalog-service", e);
        }
        if (response == null || response.data() == null || response.data().productsByIds() == null
                || (response.errors() != null && !response.errors().isEmpty())) {
            log.warn("catalog-service answered without products");
            throw new DependencyUnavailableException("catalog-service", null);
        }
        Map<String, String> skus = new HashMap<>();
        response.data().productsByIds().forEach(product -> skus.put(product.id(), product.sku()));
        return skus;
    }
}
