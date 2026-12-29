package se.aurellgoods.platform.work;

/** A work item that can never succeed (malformed, unknown order). It goes to the dead-letter queue without retries. */
public class PermanentFailure extends RuntimeException {

    public PermanentFailure(String message) {
        super(message);
    }
}
