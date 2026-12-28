package se.aurellgoods.order.checkout;

import java.time.Duration;
import java.util.List;
import java.util.SortedMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;

import se.aurellgoods.contracts.inventory.v1.InventoryServiceGrpc;
import se.aurellgoods.contracts.inventory.v1.ReleaseStockRequest;
import se.aurellgoods.contracts.inventory.v1.ReserveStockRequest;
import se.aurellgoods.contracts.inventory.v1.ReserveStockResponse;
import se.aurellgoods.contracts.inventory.v1.StockLine;
import se.aurellgoods.order.clients.DependencyUnavailableException;

/** inventory-service's gRPC API (libs/contracts/grpc/inventory.v1.proto), the only gRPC call on the checkout path. */
@Slf4j
@Component
@RequiredArgsConstructor
public class InventoryClient {

    static final Duration DEADLINE = Duration.ofSeconds(3);

    private final InventoryServiceGrpc.InventoryServiceBlockingStub inventory;

    public record Shortage(String productId, int requested, int available) {
    }

    /** Either reserved, or not, with what is missing. */
    public record Reservation(boolean reserved, List<Shortage> shortages) {
    }

    /**
     * Idempotent by order ID: inventory-service returns its first answer again.
     *
     * @throws ReservationConflictException if the order ID's reservation has ended or holds other lines
     */
    public Reservation reserve(UUID orderId, SortedMap<String, Integer> quantities) {
        ReserveStockRequest.Builder request = ReserveStockRequest.newBuilder().setOrderId(orderId.toString());
        quantities.forEach((productId, quantity) ->
                request.addLines(StockLine.newBuilder().setProductId(productId).setQuantity(quantity)));
        ReserveStockResponse response;
        try {
            response = stub().reserveStock(request.build());
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() == Status.Code.FAILED_PRECONDITION) {
                throw new ReservationConflictException(e);
            }
            log.warn("ReserveStock for order {} failed: {}", orderId, e.getStatus().getCode());
            throw new DependencyUnavailableException("inventory-service", e);
        } catch (OAuth2AuthorizationException | IllegalStateException e) {
            throw noToken("ReserveStock", orderId, e);
        }
        return switch (response.getResult()) {
            case RESERVED -> new Reservation(true, List.of());
            case INSUFFICIENT_STOCK -> new Reservation(false, response.getShortagesList().stream()
                    .map(s -> new Shortage(s.getProductId(), s.getRequested(), s.getAvailable())).toList());
            default -> throw new DependencyUnavailableException("inventory-service",
                    new IllegalStateException("Unexpected result " + response.getResult()));
        };
    }

    /** True if units were given back; false if there was nothing to release. */
    public boolean release(UUID orderId, String reason) {
        try {
            return stub().releaseStock(ReleaseStockRequest.newBuilder()
                    .setOrderId(orderId.toString()).setReason(reason).build()).getReleased();
        } catch (StatusRuntimeException e) {
            log.warn("ReleaseStock for order {} failed: {}", orderId, e.getStatus().getCode());
            throw new DependencyUnavailableException("inventory-service", e);
        } catch (OAuth2AuthorizationException | IllegalStateException e) {
            throw noToken("ReleaseStock", orderId, e);
        }
    }

    /** The identity provider gave us no token, so the call was never sent. */
    private static DependencyUnavailableException noToken(String call, UUID orderId, RuntimeException e) {
        log.warn("{} for order {} not sent, no service token: {}", call, orderId, e.getClass().getSimpleName());
        return new DependencyUnavailableException("inventory-service", e);
    }

    private InventoryServiceGrpc.InventoryServiceBlockingStub stub() {
        return inventory.withDeadlineAfter(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
    }
}
