package se.aurellgoods.payment.provider;

/**
 * A provider call that did not succeed. {@code retryable}: the provider was unavailable (5xx, timeout), so try again
 * later. Otherwise the provider refused the request (4xx) and repeating it will not help.
 */
public class ProviderException extends RuntimeException {

    private final boolean retryable;

    public ProviderException(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
