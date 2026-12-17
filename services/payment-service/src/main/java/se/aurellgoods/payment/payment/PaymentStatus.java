package se.aurellgoods.payment.payment;

/** PaymentStatus in libs/contracts/openapi/payment-service.v1.yaml. */
public enum PaymentStatus {
    /** Waiting for the provider's payment page. */
    PENDING,
    /** The shopper has the payment page. */
    AWAITING_SHOPPER,
    /** The shopper approved and the provider accepted; captured once stock is reserved. */
    AUTHORIZED,
    CAPTURED,
    FAILED;

    public boolean isFinal() {
        return this == CAPTURED || this == FAILED;
    }
}
