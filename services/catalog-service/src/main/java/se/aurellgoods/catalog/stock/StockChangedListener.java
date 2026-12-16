package se.aurellgoods.catalog.stock;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.catalog.product.CatalogService;
import se.aurellgoods.platform.messaging.EventHeaders;
import se.aurellgoods.platform.messaging.IdempotentConsumer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps {@code Product.stockAvailable} in sync with inventory-service
 * (libs/contracts/events/inventory.stock-changed.v1.schema.json). Each event carries an absolute level; duplicates are
 * skipped by event ID and stale events by occurred-at.
 */
@Component
public class StockChangedListener {

    static final String CONSUMER = "catalog-service.stock-changed";

    private static final Logger log = LoggerFactory.getLogger(StockChangedListener.class);

    private final CatalogService catalog;
    private final IdempotentConsumer idempotentConsumer;
    private final JsonMapper jsonMapper;

    public StockChangedListener(CatalogService catalog, IdempotentConsumer idempotentConsumer, JsonMapper jsonMapper) {
        this.catalog = catalog;
        this.idempotentConsumer = idempotentConsumer;
        this.jsonMapper = jsonMapper;
    }

    record StockChanged(String productId, Integer available) {
    }

    @KafkaListener(topics = "${catalog.stock-changed-topic}")
    @Transactional
    public void on(ConsumerRecord<String, String> record) {
        UUID eventId;
        StockChanged event;
        Instant occurredAt;
        try {
            eventId = EventHeaders.eventId(record.headers());
            event = parse(record.value());
            occurredAt = occurredAt(record);
        } catch (RuntimeException e) {
            // A malformed event will never parse; retrying would block the partition. Payload is not logged.
            log.warn("Skipping malformed stock event {}-{}@{}: {}", record.topic(), record.partition(), record.offset(),
                    e.getClass().getSimpleName());
            return;
        }
        idempotentConsumer.runOnce(CONSUMER, eventId, () -> {
            if (!catalog.applyStockChange(event.productId(), event.available(), occurredAt)) {
                log.debug("Stock event {} not applied: unknown product or a newer level is stored", eventId);
            }
        });
    }

    private StockChanged parse(String json) {
        StockChanged event = jsonMapper.readValue(json, StockChanged.class);
        if (event.productId() == null || event.productId().isBlank() || event.available() == null || event.available() < 0) {
            throw new IllegalArgumentException("Stock event violates the contract");
        }
        return event;
    }

    private static Instant occurredAt(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader(EventHeaders.OCCURRED_AT);
        return header == null
                ? Instant.ofEpochMilli(record.timestamp())
                : Instant.parse(new String(header.value(), StandardCharsets.UTF_8));
    }
}
