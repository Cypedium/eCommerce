package se.aurellgoods.catalog.graphql;

import graphql.analysis.FieldComplexityEnvironment;
import graphql.analysis.MaxQueryComplexityInstrumentation;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Caps what one request may ask for. Without a cap, a query that repeats a product list under hundreds of aliases runs
 * them in parallel and takes every database connection, so checkout cannot read prices. Refused before anything runs.
 */
@Configuration(proxyBeanMethods = false)
public class QueryLimits {

    /** Each top-level field runs its own database queries; the fields below it only read what those loaded. */
    static final int ROOT_FIELD_COST = 20;
    static final int FIELD_COST = 1;
    /** Three full product reads. Our own clients send one per request, about 50. */
    static final int MAX_COST = 150;

    @Bean
    MaxQueryComplexityInstrumentation queryCostLimit() {
        return new MaxQueryComplexityInstrumentation(MAX_COST, QueryLimits::cost);
    }

    private static int cost(FieldComplexityEnvironment field, int childCost) {
        if (field.getParentEnvironment() != null) {
            return FIELD_COST + childCost;
        }
        // Introspection reads no data, and its standard query is far larger than any product query.
        boolean introspection = field.getFieldDefinition().getName().startsWith("__");
        return introspection ? ROOT_FIELD_COST : ROOT_FIELD_COST + childCost;
    }
}
