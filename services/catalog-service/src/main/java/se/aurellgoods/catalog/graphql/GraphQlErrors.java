package se.aurellgoods.catalog.graphql;

import java.sql.SQLException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.schema.DataFetchingEnvironment;
import jakarta.validation.ConstraintViolationException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.graphql.data.method.annotation.GraphQlExceptionHandler;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.web.bind.annotation.ControllerAdvice;

import se.aurellgoods.catalog.product.CatalogException;

/**
 * Maps refused requests to GraphQL errors with a classification, never echoing input values. Access denials are
 * mapped by Spring for GraphQL's security resolver (FORBIDDEN); anything else becomes INTERNAL_ERROR without details.
 */
@ControllerAdvice
public class GraphQlErrors {

    static final String INVALID_INPUT = "Invalid input";
    static final String DUPLICATE = "A product with this slug or SKU already exists";
    private static final String UNIQUE_VIOLATION = "23505";

    @GraphQlExceptionHandler
    GraphQLError invalidInput(ConstraintViolationException ex, DataFetchingEnvironment env) {
        List<Map<String, String>> violations = ex.getConstraintViolations().stream()
                .map(v -> Map.of("field", fieldPath(v.getPropertyPath().toString()), "message", v.getMessage()))
                .sorted(Comparator.comparing((Map<String, String> v) -> v.get("field")))
                .toList();
        return GraphqlErrorBuilder.newError(env).errorType(ErrorType.BAD_REQUEST).message(INVALID_INPUT)
                .extensions(Map.of("violations", violations)).build();
    }

    @GraphQlExceptionHandler
    GraphQLError refused(CatalogException ex, DataFetchingEnvironment env) {
        ErrorType type = ex.reason() == CatalogException.Reason.NOT_FOUND ? ErrorType.NOT_FOUND : ErrorType.BAD_REQUEST;
        return GraphqlErrorBuilder.newError(env).errorType(type).message(ex.getMessage()).build();
    }

    /**
     * The database refused the data. A unique violation means two admins saved the same slug or SKU at once, which the
     * pre-check cannot catch. Anything else is a value it cannot store, such as text with a NUL character.
     */
    @GraphQlExceptionHandler
    GraphQLError refusedByDatabase(DataIntegrityViolationException ex, DataFetchingEnvironment env) {
        String sqlState = ex.getMostSpecificCause() instanceof SQLException sql ? sql.getSQLState() : null;
        return GraphqlErrorBuilder.newError(env).errorType(ErrorType.BAD_REQUEST)
                .message(UNIQUE_VIOLATION.equals(sqlState) ? DUPLICATE : INVALID_INPUT).build();
    }

    /** Two edits of one product at the same moment: the version column let only the first through. */
    @GraphQlExceptionHandler
    GraphQLError editedMeanwhile(OptimisticLockingFailureException ex, DataFetchingEnvironment env) {
        return GraphqlErrorBuilder.newError(env).errorType(ErrorType.BAD_REQUEST)
                .message(CatalogException.EDITED_MEANWHILE).build();
    }

    /** "createProduct.input.images[0].url" -> "input.images[0].url": drop the method name. */
    static String fieldPath(String propertyPath) {
        int dot = propertyPath.indexOf('.');
        return dot < 0 ? propertyPath : propertyPath.substring(dot + 1);
    }
}
