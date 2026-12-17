package se.aurellgoods.payment.payment;

/** The reason in payment.failed (libs/contracts/events/payment.failed.v1.schema.json). */
public enum FailureReason {
    DECLINED,
    CANCELLED,
    EXPIRED,
    REJECTED,
    ERROR
}
