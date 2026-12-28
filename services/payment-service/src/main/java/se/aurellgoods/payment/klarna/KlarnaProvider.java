package se.aurellgoods.payment.klarna;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import se.aurellgoods.payment.PaymentProperties;
import se.aurellgoods.payment.payment.FailureReason;
import se.aurellgoods.payment.payment.Payment;
import se.aurellgoods.payment.payment.PaymentLine;
import se.aurellgoods.payment.provider.PaymentProvider;
import se.aurellgoods.payment.provider.ProviderException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Klarna Payments with the Hosted Payment Page, in test mode (the Playground). The flow:
 * <ol>
 *   <li>{@code POST /payments/v1/sessions}, then {@code POST /hpp/v1/sessions} for the page the shopper is sent to</li>
 *   <li>{@code GET /hpp/v1/sessions/{id}}: once COMPLETED it carries an authorization token</li>
 *   <li>{@code POST /payments/v1/authorizations/{token}/order}: the authorized Klarna order. Klarna makes one per token
 *   and returns it again for an identical request; a request that differs gets 409</li>
 *   <li>{@code POST /ordermanagement/v1/orders/{id}/captures} or {@code .../cancel}</li>
 *   <li>{@code GET /ordermanagement/v1/orders/{id}}: only after a refused capture, to see if it was captured before</li>
 * </ol>
 * Basic auth with the merchant's API credentials. Prices include Swedish VAT, which Klarna needs per line.
 */
@Slf4j
public class KlarnaProvider implements PaymentProvider {

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

    /** 4xx answers that say nothing about the payment: wrong or rotated credentials, a slow request, the rate limit. */
    private static final Set<Integer> RETRYABLE_REFUSALS = Set.of(HttpStatus.UNAUTHORIZED.value(),
            HttpStatus.REQUEST_TIMEOUT.value(), HttpStatus.TOO_MANY_REQUESTS.value());

    private final RestClient klarna;
    private final PaymentProperties properties;
    private final JsonMapper json;

    public KlarnaProvider(PaymentProperties properties, JsonMapper json) {
        this.properties = properties;
        this.json = json;
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
        requestFactory.setReadTimeout(READ_TIMEOUT);
        String credentials = properties.klarna().username() + ":" + properties.klarna().password();
        this.klarna = RestClient.builder()
                .baseUrl(properties.klarna().baseUrl().toString())
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION,
                        "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)))
                .build();
    }

    @Override
    public Session createSession(Payment payment, URI statusCallback) {
        JsonNode paymentSession = post("/payments/v1/sessions", orderData(payment), null);
        String paymentSessionUrl = properties.klarna().baseUrl() + "/payments/v1/sessions/"
                + paymentSession.path("session_id").asString();
        String back = payment.getReturnUrl();
        JsonNode page = post("/hpp/v1/sessions", Map.of(
                "payment_session_url", paymentSessionUrl,
                "merchant_urls", Map.of("success", back, "cancel", back, "back", back, "failure", back, "error", back,
                        "status_update", statusCallback.toString()),
                "options", Map.of("place_order_mode", "NONE")), null);
        return new Session(page.path("session_id").asString(), URI.create(page.path("redirect_url").asString()));
    }

    @Override
    public SessionState sessionState(String sessionId) {
        JsonNode session = call(() -> klarna.get().uri("/hpp/v1/sessions/{id}", sessionId)
                .retrieve().body(String.class));
        return switch (session.path("status").asString()) {
            case "COMPLETED" -> session.hasNonNull("authorization_token")
                    ? SessionState.approved(session.path("authorization_token").asString())
                    : SessionState.failed(FailureReason.ERROR);
            case "CANCELLED" -> SessionState.failed(FailureReason.CANCELLED);
            case "FAILED" -> SessionState.failed(FailureReason.DECLINED);
            case "DISABLED" -> SessionState.failed(FailureReason.EXPIRED);
            case "ERROR" -> SessionState.failed(FailureReason.ERROR);
            default -> SessionState.waiting(); // WAITING, IN_PROGRESS, MANUAL_ID_CHECK, BACK
        };
    }

    @Override
    public Authorization authorize(String authorizationToken, Payment payment) {
        JsonNode order = post("/payments/v1/authorizations/" + authorizationToken + "/order", orderData(payment), null);
        return new Authorization(order.path("order_id").asString(),
                "ACCEPTED".equals(order.path("fraud_status").asString()));
    }

    @Override
    public void capture(String providerOrderId, long amount, String idempotencyKey) {
        post("/ordermanagement/v1/orders/" + providerOrderId + "/captures", Map.of("captured_amount", amount),
                idempotencyKey);
    }

    @Override
    public boolean isCaptured(String providerOrderId, long amount) {
        JsonNode order = call(() -> klarna.get().uri("/ordermanagement/v1/orders/{id}", providerOrderId)
                .retrieve().body(String.class));
        return order.path("captured_amount").asLong(0) >= amount;
    }

    @Override
    public void cancel(String providerOrderId) {
        post("/ordermanagement/v1/orders/" + providerOrderId + "/cancel", Map.of(), null);
    }

    /**
     * The order as Klarna wants it: amounts in minor units, VAT per line and in total, the sums matching. The fields are
     * sorted, because Map.of orders them differently in every JVM and a repeated authorization must be identical.
     */
    Map<String, Object> orderData(Payment payment) {
        int vatRate = properties.vatRate();
        List<Map<String, Object>> lines = payment.getLines().stream().<Map<String, Object>>map(line -> new TreeMap<>(Map.of(
                "type", "physical",
                "reference", line.getProductId(),
                "name", line.getName(),
                "quantity", line.getQuantity(),
                "unit_price", line.getUnitAmount(),
                "tax_rate", vatRate,
                "total_amount", line.total(),
                "total_tax_amount", vat(line, vatRate)))).toList();
        long tax = payment.getLines().stream().mapToLong(line -> vat(line, vatRate)).sum();
        return new TreeMap<>(Map.of(
                "purchase_country", properties.klarna().purchaseCountry(),
                "purchase_currency", payment.getCurrency(),
                "locale", properties.klarna().locale(),
                "order_amount", payment.getAmount(),
                "order_tax_amount", tax,
                "order_lines", lines,
                "merchant_reference1", payment.getOrderNumber(),
                "merchant_reference2", payment.getOrderId().toString()));
    }

    /** Klarna's formula for prices that include VAT: total - total * 10000 / (10000 + rate). */
    static long vat(PaymentLine line, int vatRate) {
        long total = line.total();
        return total - Math.round(total * 10_000.0 / (10_000 + vatRate));
    }

    private JsonNode post(String path, Object body, String idempotencyKey) {
        return call(() -> {
            RestClient.RequestBodySpec request = klarna.post().uri(path).contentType(MediaType.APPLICATION_JSON);
            if (idempotencyKey != null) {
                request.header("Klarna-Idempotency-Key", idempotencyKey);
            }
            return request.body(json.writeValueAsString(body)).retrieve().body(String.class);
        });
    }

    private static boolean isRetryable(HttpStatusCode status) {
        return status.is5xxServerError() || RETRYABLE_REFUSALS.contains(status.value());
    }

    private JsonNode call(java.util.function.Supplier<String> request) {
        try {
            String body = request.get();
            return body == null || body.isBlank() ? json.createObjectNode() : json.readTree(body);
        } catch (HttpStatusCodeException e) {
            // Klarna's error body can echo order data; only the status is logged.
            log.warn("Klarna answered {}", e.getStatusCode().value());
            throw new ProviderException("Klarna answered " + e.getStatusCode().value(), isRetryable(e.getStatusCode()), e);
        } catch (ResourceAccessException e) {
            log.warn("Klarna unreachable: {}", e.getClass().getSimpleName());
            throw new ProviderException("Klarna unreachable", true, e);
        }
    }
}
