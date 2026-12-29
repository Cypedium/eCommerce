package se.aurellgoods.notification.clients;

/** A service this one calls did not answer usefully. The work is retried. */
public class DependencyUnavailableException extends RuntimeException {

    public DependencyUnavailableException(String service, Throwable cause) {
        super(service + " is unavailable", cause);
    }
}
