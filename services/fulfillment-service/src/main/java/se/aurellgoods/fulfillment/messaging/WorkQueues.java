package se.aurellgoods.fulfillment.messaging;

/** Queue names (libs/contracts/amqp/README.md). */
public final class WorkQueues {

    public static final String PICK = "fulfillment.pick";
    public static final String LABEL_REQUEST = "label.request";
    public static final String LABEL_RESULT = "label.result";

    private WorkQueues() {
    }
}
