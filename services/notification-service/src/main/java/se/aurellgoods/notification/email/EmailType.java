package se.aurellgoods.notification.email;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** The emails a shopper can get, at most one of each per order. */
@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum EmailType {

    ORDER_CONFIRMED("order-confirmed", "Your order %s is confirmed"),
    ORDER_SHIPPED("order-shipped", "Your order %s has shipped");

    /** Name of templates/html/*.html and templates/text/*.txt. */
    private final String template;
    private final String subject;

    String subject(String orderNumber) {
        return subject.formatted(orderNumber);
    }
}
