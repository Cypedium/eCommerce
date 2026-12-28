package se.aurellgoods.inventory.grpc;

import java.util.SortedMap;
import java.util.TreeMap;

import com.google.protobuf.Timestamp;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import se.aurellgoods.contracts.inventory.v1.InventoryServiceGrpc;
import se.aurellgoods.contracts.inventory.v1.ReleaseStockRequest;
import se.aurellgoods.contracts.inventory.v1.ReleaseStockResponse;
import se.aurellgoods.contracts.inventory.v1.ReserveStockRequest;
import se.aurellgoods.contracts.inventory.v1.ReserveStockResponse;
import se.aurellgoods.contracts.inventory.v1.StockLine;
import se.aurellgoods.inventory.reservation.ReservationService;
import se.aurellgoods.inventory.reservation.ReserveOutcome;

/** libs/contracts/grpc/inventory.v1.proto. Authentication and the scope check happen in the interceptor. */
@Service
@RequiredArgsConstructor
public class InventoryGrpcService extends InventoryServiceGrpc.InventoryServiceImplBase {

    static final int MAX_ID_LENGTH = 64;
    static final int MAX_LINES = 100;
    static final int MAX_QUANTITY = 999;
    static final int MAX_REASON_LENGTH = 200;

    private final ReservationService reservations;

    @Override
    public void reserveStock(ReserveStockRequest request, StreamObserver<ReserveStockResponse> response) {
        String orderId;
        SortedMap<String, Integer> lines;
        try {
            orderId = id("order_id", request.getOrderId());
            lines = lines(request);
        } catch (IllegalArgumentException e) {
            response.onError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asRuntimeException());
            return;
        }
        ReserveOutcome outcome;
        try {
            outcome = reservations.reserve(orderId, lines);
        } catch (DataIntegrityViolationException raceOnOrderId) {
            // A concurrent call for the same order won the unique constraint; return its answer.
            outcome = reservations.outcomeFor(orderId, lines).orElseThrow(() -> raceOnOrderId);
        }
        switch (outcome) {
            case ReserveOutcome.Reserved reserved -> reply(response, toResponse(reserved));
            case ReserveOutcome.InsufficientStock insufficient -> reply(response, toResponse(insufficient));
            case ReserveOutcome.Conflict conflict -> response.onError(
                    Status.FAILED_PRECONDITION.withDescription(conflict.reason()).asRuntimeException());
        }
    }

    @Override
    public void releaseStock(ReleaseStockRequest request, StreamObserver<ReleaseStockResponse> response) {
        String orderId;
        try {
            orderId = id("order_id", request.getOrderId());
            if (request.getReason().length() > MAX_REASON_LENGTH) {
                throw new IllegalArgumentException("reason is longer than " + MAX_REASON_LENGTH + " characters");
            }
        } catch (IllegalArgumentException e) {
            response.onError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asRuntimeException());
            return;
        }
        String reason = request.getReason().isBlank() ? "released by order-service" : request.getReason();
        boolean released = reservations.release(orderId, reason);
        response.onNext(ReleaseStockResponse.newBuilder().setReleased(released).build());
        response.onCompleted();
    }

    private static SortedMap<String, Integer> lines(ReserveStockRequest request) {
        if (request.getLinesCount() == 0 || request.getLinesCount() > MAX_LINES) {
            throw new IllegalArgumentException("lines must have 1 to " + MAX_LINES + " entries");
        }
        SortedMap<String, Integer> lines = new TreeMap<>();
        for (StockLine line : request.getLinesList()) {
            String productId = id("product_id", line.getProductId());
            if (line.getQuantity() < 1 || line.getQuantity() > MAX_QUANTITY) {
                throw new IllegalArgumentException("quantity must be 1 to " + MAX_QUANTITY);
            }
            lines.merge(productId, line.getQuantity(), Integer::sum);
        }
        return lines;
    }

    private static String id(String field, String value) {
        if (value.isBlank() || value.length() > MAX_ID_LENGTH) {
            throw new IllegalArgumentException(field + " must be 1 to " + MAX_ID_LENGTH + " characters");
        }
        return value;
    }

    private static void reply(StreamObserver<ReserveStockResponse> response, ReserveStockResponse answer) {
        response.onNext(answer);
        response.onCompleted();
    }

    private static ReserveStockResponse toResponse(ReserveOutcome.Reserved reserved) {
        ReserveStockResponse.Builder builder = ReserveStockResponse.newBuilder()
                .setResult(ReserveStockResponse.Result.RESERVED)
                .setReservationId(reserved.reservationId().toString());
        if (reserved.expiresAt() != null) {
            builder.setExpiresAt(Timestamp.newBuilder()
                    .setSeconds(reserved.expiresAt().getEpochSecond())
                    .setNanos(reserved.expiresAt().getNano()));
        }
        return builder.build();
    }

    private static ReserveStockResponse toResponse(ReserveOutcome.InsufficientStock insufficient) {
        ReserveStockResponse.Builder builder = ReserveStockResponse.newBuilder()
                .setResult(ReserveStockResponse.Result.INSUFFICIENT_STOCK);
        insufficient.shortages().forEach(s -> builder.addShortagesBuilder()
                .setProductId(s.getProductId()).setRequested(s.getRequested()).setAvailable(s.getAvailable()));
        return builder.build();
    }
}
