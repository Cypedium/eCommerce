package se.aurellgoods.inventory.admin;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import se.aurellgoods.inventory.stock.Stock;
import se.aurellgoods.inventory.stock.StockChangedException;
import se.aurellgoods.inventory.stock.StockConflictException;
import se.aurellgoods.inventory.stock.StockService;

/** libs/contracts/openapi/inventory-admin.v1.yaml (user story 6). */
@RestController
@RequestMapping("/v1/admin/stock")
@RequiredArgsConstructor
public class AdminStockController {

    static final String PRODUCT_ID = "[A-Za-z0-9][A-Za-z0-9_-]{0,63}";

    private final StockService stock;

    /** expectedOnHand is optional: the value the admin saw before counting. */
    public record SetStock(@NotNull @Min(0) @Max(1_000_000) Integer onHand, @Min(0) @Max(1_000_000) Integer expectedOnHand) {
    }

    public record StockLevel(String productId, int onHand, int reserved, int available) {

        static StockLevel of(Stock stock) {
            return new StockLevel(stock.getProductId(), stock.getOnHand(), stock.getReserved(), stock.available());
        }
    }

    /** A product whose stock was never set has no row yet, and so no units. */
    @GetMapping("/{productId}")
    @PreAuthorize("hasRole('admin')")
    public StockLevel level(@PathVariable @Pattern(regexp = PRODUCT_ID) String productId) {
        return stock.find(productId).map(StockLevel::of).orElseGet(() -> new StockLevel(productId, 0, 0, 0));
    }

    @PutMapping("/{productId}")
    @PreAuthorize("hasRole('admin')")
    public StockLevel setOnHand(@PathVariable @Pattern(regexp = PRODUCT_ID) String productId,
            @Valid @RequestBody SetStock body) {
        try {
            return StockLevel.of(stock.setOnHand(productId, body.onHand(), body.expectedOnHand()));
        } catch (StockConflictException e) {
            throw conflict("onHand would drop below the " + e.getReserved() + " reserved units", e);
        } catch (StockChangedException e) {
            throw conflict("Nothing was saved: units on hand changed from " + e.getExpected() + " to " + e.getActual()
                    + " in the meantime. Count again", e);
        }
    }

    private static ErrorResponseException conflict(String detail, Exception cause) {
        return new ErrorResponseException(HttpStatus.CONFLICT,
                ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail), cause);
    }
}
