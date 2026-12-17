package se.aurellgoods.payment.simulator;

import java.net.URI;
import java.util.Locale;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import se.aurellgoods.payment.payment.Payment;
import se.aurellgoods.payment.payment.PaymentProcessor;
import se.aurellgoods.payment.payment.PaymentQueries;
import se.aurellgoods.payment.payment.PaymentStatus;

/**
 * The simulator's "hosted payment page" (local profile only): approve or decline, then back to the storefront.
 * No token, like a real provider's page; the unguessable session ID in the URL is what protects it.
 */
@RestController
@ConditionalOnProperty(name = "payment.provider", havingValue = "simulator")
@RequiredArgsConstructor
public class SimulatorController {

    private final SimulatorProvider simulator;
    private final PaymentQueries queries;
    private final PaymentProcessor processor;

    @GetMapping(value = SimulatorProvider.PAGE_PATH + "{sessionId}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> page(@PathVariable String sessionId) {
        Payment payment = queries.bySession(sessionId).orElse(null);
        if (payment == null || payment.getStatus() != PaymentStatus.AWAITING_SHOPPER) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.TEXT_HTML)
                    .body(html("Payment not available", "<h1>This payment is no longer open</h1>"));
        }
        String amount = String.format(Locale.ROOT, "%,.2f %s", payment.getAmount() / 100.0, payment.getCurrency());
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html("Payment simulator", """
                <h1>Pay %s</h1>
                <p>Order %s. Local payment simulator: no money moves and Klarna is not involved.</p>
                <form method="post">
                  <button name="decision" value="approve">Approve</button>
                  <button name="decision" value="decline">Decline</button>
                </form>""".formatted(HtmlUtils.htmlEscape(amount), HtmlUtils.htmlEscape(payment.getOrderNumber()))));
    }

    @PostMapping(SimulatorProvider.PAGE_PATH + "{sessionId}")
    public ResponseEntity<String> decide(@PathVariable String sessionId, @RequestParam String decision) {
        Payment payment = queries.bySession(sessionId).orElse(null);
        if (payment == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.TEXT_HTML)
                    .body(html("Payment not available", "<h1>Unknown payment</h1>"));
        }
        simulator.decide(sessionId, "approve".equals(decision));
        processor.advance(payment.getId());
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create(payment.getReturnUrl())).build();
    }

    private static String html(String title, String body) {
        return """
                <!DOCTYPE html>
                <html lang="en"><head><meta charset="utf-8"><title>%s</title>
                <style>body{font-family:system-ui,sans-serif;max-width:32rem;margin:4rem auto;padding:0 1rem}
                button{font-size:1rem;padding:.6rem 1.2rem;margin-right:.5rem}</style></head>
                <body>%s</body></html>""".formatted(title, body);
    }
}
