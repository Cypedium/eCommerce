package se.aurellgoods.order.order;

import java.util.Set;

/** The saga's states (CLAUDE.md §6). The happy path only moves forward; failures end it before payment. */
public enum OrderStatus {
    PLACED,
    STOCK_RESERVED,
    PAYMENT_CAPTURED,
    PACKED,
    SHIPPED,
    PAYMENT_FAILED,
    CANCELLED;

    /** Still waiting for payment: may fail, be cancelled or time out. */
    public static final Set<OrderStatus> AWAITING_PAYMENT = Set.of(PLACED, STOCK_RESERVED);

    public boolean isFinal() {
        return this == SHIPPED || this == PAYMENT_FAILED || this == CANCELLED;
    }

    /** Whether the saga may move from this status to {@code next}. Stale and duplicate steps are refused. */
    public boolean canMoveTo(OrderStatus next) {
        return switch (next) {
            case PLACED -> false;
            case STOCK_RESERVED -> this == PLACED;
            case PAYMENT_FAILED, CANCELLED -> AWAITING_PAYMENT.contains(this);
            case PAYMENT_CAPTURED -> AWAITING_PAYMENT.contains(this);
            // Different topics, so a later fact may arrive first. Only paid orders are packed, and only packed ones
            // shipped, so the later fact also proves the steps it overtook.
            case PACKED -> AWAITING_PAYMENT.contains(this) || this == PAYMENT_CAPTURED;
            case SHIPPED -> AWAITING_PAYMENT.contains(this) || this == PAYMENT_CAPTURED || this == PACKED;
        };
    }
}
