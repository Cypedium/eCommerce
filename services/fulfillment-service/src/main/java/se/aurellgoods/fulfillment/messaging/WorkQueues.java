package se.aurellgoods.fulfillment.messaging;

/** Queue and exchange names (libs/contracts/amqp/README.md). */
public final class WorkQueues {

    public static final String PICK = "fulfillment.pick";
    public static final String LABEL_REQUEST = "label.request";
    public static final String LABEL_RESULT = "label.result";

    public static final String RETRY_EXCHANGE = "work.retry";
    public static final String DEAD_LETTER_EXCHANGE = "work.dead-letter";

    public static final String ATTEMPT_HEADER = "x-attempt";
    public static final String FAILURE_HEADER = "x-failure";

    private WorkQueues() {
    }

    public static String retryQueue(String queue, int wait) {
        return queue + ".retry." + wait;
    }

    public static String deadLetterQueue(String queue) {
        return queue + ".dlq";
    }
}
