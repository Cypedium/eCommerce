package se.aurellgoods.platform.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * 404 problem detail "{@code <resource> not found.}", for a resource that does not exist or that the caller may not
 * see. The two cases look the same, so a caller cannot probe for other users' IDs.
 */
public class NotFoundException extends ErrorResponseException {

    public NotFoundException(String resource) {
        super(HttpStatus.NOT_FOUND, ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, resource + " not found."), null);
    }
}
