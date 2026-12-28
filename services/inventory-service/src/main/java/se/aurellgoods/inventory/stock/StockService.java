package se.aurellgoods.inventory.stock;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.inventory.events.InventoryEvents;

/** Every change to stock levels goes through here, so each one also emits inventory.stock-changed. */
@Service
@RequiredArgsConstructor
public class StockService {

    private final StockRepository stocks;
    private final InventoryEvents events;
    private final Clock clock;

    /** Locks the stock rows of these products, in product-ID order. Products without a row are left out. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, Stock> lock(SortedMap<String, Integer> lines) {
        return stocks.lockAll(lines.keySet()).stream().collect(Collectors.toMap(Stock::getProductId, Function.identity()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(Map<String, Stock> locked, Map<String, Integer> lines) {
        lines.forEach((productId, quantity) -> locked.get(productId).reserve(quantity, clock.instant()));
        changed(locked.values());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void release(Map<String, Stock> locked, Map<String, Integer> lines) {
        lines.forEach((productId, quantity) -> {
            Stock stock = locked.get(productId);
            if (stock != null) {
                stock.release(quantity, clock.instant());
            }
        });
        changed(locked.values());
    }

    /** Reserved units are sold. Available stock is unchanged, so no event. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void commitReserved(Map<String, Stock> locked, Map<String, Integer> lines) {
        lines.forEach((productId, quantity) -> locked.get(productId).commitReserved(quantity, clock.instant()));
    }

    /** Sells units that are no longer reserved. Returns false (and changes nothing) unless every line is available. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean takeAvailable(Map<String, Stock> locked, Map<String, Integer> lines) {
        boolean enough = lines.entrySet().stream()
                .allMatch(line -> locked.containsKey(line.getKey()) && locked.get(line.getKey()).available() >= line.getValue());
        if (!enough) {
            return false;
        }
        lines.forEach((productId, quantity) -> locked.get(productId).takeAvailable(quantity, clock.instant()));
        changed(locked.values());
        return true;
    }

    @Transactional(readOnly = true)
    public Optional<Stock> find(String productId) {
        return stocks.findById(productId);
    }

    /**
     * Admin edit: sets on-hand, creating the row if needed. With an expected value (nullable), it is refused if on-hand
     * is no longer that: units sold since the admin looked would otherwise be put back on sale.
     */
    @Transactional
    public Stock setOnHand(String productId, int onHand, Integer expectedOnHand) {
        stocks.ensureExists(productId);
        Stock stock = stocks.lockAll(List.of(productId)).getFirst();
        if (expectedOnHand != null && expectedOnHand != stock.getOnHand()) {
            throw new StockChangedException(productId, expectedOnHand, stock.getOnHand());
        }
        int availableBefore = stock.available();
        stock.setOnHand(onHand, clock.instant());
        if (stock.available() != availableBefore) {
            changed(List.of(stock));
        }
        return stock;
    }

    private void changed(java.util.Collection<Stock> changed) {
        changed.forEach(events::stockChanged);
    }
}
