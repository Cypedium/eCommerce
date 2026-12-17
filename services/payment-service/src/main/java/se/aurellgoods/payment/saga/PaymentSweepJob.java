package se.aurellgoods.payment.saga;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import se.aurellgoods.payment.payment.PaymentProcessor;
import se.aurellgoods.payment.payment.PaymentRepository;

/**
 * Moves every open payment along: retries the provider after an outage, asks Klarna for sessions whose callback never
 * arrived (Klarna cannot reach localhost), captures once stock is reserved, and fails payments after 15 minutes.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentSweepJob {

    static final int BATCH = 100;

    private final PaymentRepository payments;
    private final PaymentProcessor processor;

    @Scheduled(fixedDelayString = "${payment.sweep-interval:10s}", initialDelayString = "${payment.sweep-interval:10s}")
    public void sweep() {
        for (var paymentId : payments.findOpen(BATCH)) {
            try {
                processor.advance(paymentId);
            } catch (RuntimeException e) {
                log.warn("Sweeping payment {} failed: {}", paymentId, e.getClass().getSimpleName());
            }
        }
    }
}
