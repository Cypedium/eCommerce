package se.aurellgoods.order.clients;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** catalog-service or inventory-service did not answer usefully. The shopper may try again (503 problem detail). */
public class DependencyUnavailableException extends ErrorResponseException {

    public DependencyUnavailableException(String dependency, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                dependency + " is unavailable. Please try again shortly."), cause);
    }
}
