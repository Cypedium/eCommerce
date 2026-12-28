package se.aurellgoods.payment.saga;

import lombok.RequiredArgsConstructor;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import se.aurellgoods.payment.payment.PaymentRepository;
import se.aurellgoods.payment.payment.PaymentWorkers;

/**
 * Moves every open payment along: retries the provider after an outage, asks Klarna for sessions whose callback never
 * arrived (Klarna cannot reach localhost), captures once stock is reserved, and fails payments after 14 minutes.
 */
@Component
@RequiredArgsConstructor
public class PaymentSweepJob {

    private final PaymentRepository payments;
    private final PaymentWorkers workers;

    @Scheduled(fixedDelayString = "${payment.sweep-interval:10s}", initialDelayString = "${payment.sweep-interval:10s}")
    public void sweep() throws InterruptedException {
        workers.advanceAll(payments.findOpen());
    }
}
