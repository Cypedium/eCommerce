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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import se.aurellgoods.inventory.stock.Stock;
import se.aurellgoods.inventory.stock.StockConflictException;
import se.aurellgoods.inventory.stock.StockService;

/** libs/contracts/openapi/inventory-admin.v1.yaml (user story 6). */
@RestController
@RequestMapping("/v1/admin/stock")
@RequiredArgsConstructor
public class AdminStockController {

    static final String PRODUCT_ID = "[A-Za-z0-9][A-Za-z0-9_-]{0,63}";

    private final StockService stock;

    public record SetStock(@NotNull @Min(0) @Max(1_000_000) Integer onHand) {
    }

    public record StockLevel(String productId, int onHand, int reserved, int available) {
    }

    @PutMapping("/{productId}")
    @PreAuthorize("hasRole('admin')")
    public StockLevel setOnHand(@PathVariable @Pattern(regexp = PRODUCT_ID) String productId,
            @Valid @RequestBody SetStock body) {
        try {
            Stock updated = stock.setOnHand(productId, body.onHand());
            return new StockLevel(updated.getProductId(), updated.getOnHand(), updated.getReserved(), updated.available());
        } catch (StockConflictException e) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                    "onHand would drop below the " + e.getReserved() + " reserved units");
            throw new ErrorResponseException(HttpStatus.CONFLICT, problem, e);
        }
    }
}
