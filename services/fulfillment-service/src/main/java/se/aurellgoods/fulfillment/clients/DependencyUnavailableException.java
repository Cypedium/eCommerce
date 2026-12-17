package se.aurellgoods.fulfillment.clients;

/** order-service or catalog-service did not answer usefully. The work item is retried later. */
public class DependencyUnavailableException extends RuntimeException {

    public DependencyUnavailableException(String dependency, Throwable cause) {
        super(dependency + " is unavailable", cause);
    }
}
