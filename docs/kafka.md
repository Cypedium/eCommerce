# Kafka topics, producers and consumers

Every Kafka producer and consumer in the services as the code stands today. Producers write through the transactional outbox (`outbox.publish(...)`), and consumers are `@KafkaListener` methods behind an idempotent-consumer check. Topic names come from each service's `application.yml`.

See also: [Kafka: producing and consuming](kafka-producing-and-consuming.md) (how a producer and a consumer are written, with code; Swedish: [Kafka: producera och konsumera](kafka-producera-och-konsumera.md)) and [Outbox flow](outbox-flow.md) (the relay and its failure cases).

```mermaid
flowchart LR
    %% Services
    order["order-service"]
    inventory["inventory-service"]
    payment["payment-service"]
    fulfillment["fulfillment-service"]
    catalog["catalog-service"]
    notification["notification-service"]

    %% Topics
    tOrderPlaced(["order.placed<br/><i>OrderPlaced</i>"])
    tStockChanged(["inventory.stock-changed<br/><i>StockChanged</i>"])
    tStockReserved(["inventory.stock-reserved<br/><i>StockReserved</i>"])
    tReservationFailed(["inventory.reservation-failed<br/><i>ReservationFailed</i>"])
    tPaymentAuthorized(["payment.authorized<br/><i>PaymentAuthorized</i>"])
    tPaymentCaptured(["payment.captured<br/><i>PaymentCaptured</i>"])
    tPaymentFailed(["payment.failed<br/><i>PaymentFailed</i>"])
    tPacked(["fulfillment.packed<br/><i>OrderPacked</i>"])
    tShipped(["fulfillment.shipped<br/><i>OrderShipped</i>"])

    %% Producers
    order --> tOrderPlaced
    inventory --> tStockChanged
    inventory --> tStockReserved
    inventory --> tReservationFailed
    payment --> tPaymentAuthorized
    payment --> tPaymentCaptured
    payment --> tPaymentFailed
    fulfillment --> tPacked
    fulfillment --> tShipped

    %% Consumers
    tOrderPlaced -->|start payment| payment
    tStockChanged -->|update stock view| catalog
    tStockReserved -->|capture payment| payment
    tReservationFailed -->|CANCELLED| order
    tPaymentAuthorized -->|stop saga timeout| order
    tPaymentAuthorized -->|stop reservation expiry| inventory
    tPaymentCaptured -->|PAYMENT_CAPTURED| order
    tPaymentCaptured -->|commit reservation| inventory
    tPaymentCaptured -->|enqueue pick job| fulfillment
    tPaymentCaptured -->|enqueue confirmation email| notification
    tPaymentFailed -->|PAYMENT_FAILED| order
    tPaymentFailed -->|release stock| inventory
    tPacked -->|PACKED| order
    tPacked -->|request label| fulfillment
    tShipped -->|SHIPPED + tracking| order
    tShipped -->|enqueue shipped email| notification

    classDef service fill:#e8f0fe,stroke:#3b6fd8,color:#0b2a66
    classDef topic fill:#fff4e0,stroke:#d98a00,color:#5a3a00
    class order,inventory,payment,fulfillment,catalog,notification service
    class tOrderPlaced,tStockChanged,tStockReserved,tReservationFailed,tPaymentAuthorized,tPaymentCaptured,tPaymentFailed,tPacked,tShipped topic
```

## Topic table

| Topic | Event type | Key | Producer | Consumers (what they do) |
| --- | --- | --- | --- | --- |
| `order.placed` | `OrderPlaced` | `orderId` | order-service | payment-service: starts the payment |
| `inventory.stock-changed` | `StockChanged` | `productId` | inventory-service | catalog-service: updates its stock view |
| `inventory.stock-reserved` | `StockReserved` | `orderId` | inventory-service | payment-service: captures the payment |
| `inventory.reservation-failed` | `ReservationFailed` | `orderId` | inventory-service | order-service: order → `CANCELLED` |
| `payment.authorized` | `PaymentAuthorized` | `orderId` | payment-service | order-service: the order no longer times out<br>inventory-service: the reservation no longer expires |
| `payment.captured` | `PaymentCaptured` | `orderId` | payment-service | order-service: order → `PAYMENT_CAPTURED`<br>inventory-service: commits the reservation<br>fulfillment-service: sends a pick job to RabbitMQ `fulfillment.pick`<br>notification-service: queues the confirmation email on RabbitMQ `notify.email` |
| `payment.failed` | `PaymentFailed` | `orderId` | payment-service | order-service: order → `PAYMENT_FAILED`<br>inventory-service: releases the stock |
| `fulfillment.packed` | `OrderPacked` | `orderId` | fulfillment-service | order-service: order → `PACKED`<br>fulfillment-service: requests a shipping label |
| `fulfillment.shipped` | `OrderShipped` | `orderId` | fulfillment-service | order-service: order → `SHIPPED` with tracking number<br>notification-service: queues the shipped email on RabbitMQ `notify.email` |

## Notes

- inventory-service publishes `stock-reserved` and `reservation-failed` when order-service calls gRPC `ReserveStock` at checkout, not in response to a Kafka event.
- fulfillment-service consumes its own `fulfillment.packed` topic, so the label request goes through the outbox and is retried like any other consumer.
- Where the code lives:
  - Producers: `OrderEvents`, `InventoryEvents`, `PaymentEvents`, `FulfillmentEvents`
  - Consumers: each service's `SagaEventsListener`, inventory's `PaymentEventsListener` and catalog's `StockChangedListener`
