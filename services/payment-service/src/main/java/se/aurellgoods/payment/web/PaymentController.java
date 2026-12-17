package se.aurellgoods.payment.web;

import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import se.aurellgoods.payment.payment.PaymentProcessor;
import se.aurellgoods.payment.payment.PaymentQueries;
import se.aurellgoods.payment.payment.PaymentQueries.PaymentView;

/** libs/contracts/openapi/payment-service.v1.yaml. */
@Slf4j
@RestController
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentQueries queries;
    private final PaymentProcessor processor;

    /** The storefront polls this after checkout until nextAction holds the payment page (ADR 0005). */
    @GetMapping("/v1/payments/{orderId}")
    @PreAuthorize("hasRole('customer')")
    public PaymentView payment(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId) {
        return queries.customerPayment(jwt.getSubject(), orderId).orElseThrow(() -> new ErrorResponseException(
                HttpStatus.NOT_FOUND, ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Payment not found."), null));
    }

    /**
     * Klarna's status callback, the one endpoint without a token (platform.security.public-paths). The body is not
     * trusted: the URL's secret must match, and the processor asks Klarna for the real status.
     */
    @PostMapping("/v1/webhooks/klarna/{paymentId}")
    public ResponseEntity<Void> klarnaCallback(@PathVariable UUID paymentId, @RequestParam(required = false) String token) {
        if (!queries.callbackTokenMatches(paymentId, token)) {
            return ResponseEntity.notFound().build();
        }
        try {
            processor.advance(paymentId);
        } catch (RuntimeException e) {
            // Klarna need not retry: the sweep job picks the payment up.
            log.warn("Klarna callback for payment {} not processed: {}", paymentId, e.getClass().getSimpleName());
        }
        return ResponseEntity.noContent().build();
    }
}
