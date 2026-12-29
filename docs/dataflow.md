# Data flow

How one order moves through the system as the code stands today, from sign-in to "Shipped". Every service has its own Postgres database and never reads another's. Kafka carries facts, RabbitMQ carries work. For every topic see [kafka.md](kafka.md); for how an event is published and consumed safely see [outbox-flow.md](outbox-flow.md).

## Steps

1. **Sign in.** The shopper signs in on the storefront. Its Nuxt server (the BFF) runs Authorization Code + PKCE against Keycloak locally (Entra External ID in Azure) and keeps the tokens server-side; the browser gets only an HttpOnly session cookie ([storefront-sign-in.md](storefront-sign-in.md)).
2. **Browse.** The BFF reads products, prices and stock from catalog-service over GraphQL. Every call goes through the gateway (nginx locally, Azure API Management in the cloud), which routes it; each service checks the JWT itself.
3. **Cart.** Cart calls go to order-service over REST. order-service keeps carts in Redis, the only service that uses it.
4. **Checkout.** `POST /v1/checkout` (with an `Idempotency-Key`) makes order-service look up prices in catalog-service (GraphQL) and reserve stock in inventory-service over gRPC (`ReserveStock`). The order and the `order.placed` event are committed together in order-service's Postgres. inventory-service publishes `inventory.stock-reserved`, or `inventory.reservation-failed`, which cancels the order.
5. **Payment page.** payment-service consumes `order.placed` and opens a Klarna test-mode payment page. The storefront polls `GET /v1/payments/{orderId}` and sends the shopper there.
6. **Capture.** Klarna's callback tells payment-service the shopper approved. Once the payment is authorized and the stock is reserved, in either order, it captures and publishes `payment.captured`. The authorization itself is published as `payment.authorized`, which stops the 15-minute timers in order-service and inventory-service. A declined, cancelled or expired payment publishes `payment.failed` instead, and inventory-service releases the stock.
7. **Pick job.** On `payment.captured`, order-service moves the order to `PAYMENT_CAPTURED`, inventory-service commits the reservation, and fulfillment-service queues a work item on the RabbitMQ queue `fulfillment.pick`. Consuming it, fulfillment-service reads the order's lines and address from order-service and the SKUs from catalog-service, then opens the pick job for the warehouse. notification-service emails the shopper that the order is confirmed.
8. **Pack.** Warehouse staff claim the job and mark it packed in admin-web (`/warehouse`), which calls fulfillment-service over REST. fulfillment-service publishes `fulfillment.packed`, and order-service moves the order to `PACKED`.
9. **Label.** fulfillment-service consumes its own `fulfillment.packed` and sends a `label.request` on RabbitMQ. integration-service books one label with the carrier and answers on `label.result`. Locally it makes up a PostNord-style tracking number.
10. **Shipped.** fulfillment-service stores the shipment and publishes `fulfillment.shipped`. order-service moves the order to `SHIPPED` with the tracking number, which the shopper's order page shows. notification-service emails it to the shopper.

For both emails, notification-service turns the Kafka event into a `notify.email` work item on RabbitMQ, reads the address and lines from order-service and sends the email over SMTP. Mailpit catches it locally.

Not built yet: the Logic App that books real labels with PostNord, and integration-service's Kafka-to-Azure bridge.

## Chart

```mermaid
flowchart TB
    %% People and apps
    SHOP([Shopper])
    STAFF([Warehouse staff])
    SF["storefront-web<br/>Nuxt BFF"]
    AW["admin-web<br/>Vue SPA"]
    KC["Keycloak<br/>OIDC (Entra in Azure)"]
    GW["Gateway<br/>nginx (APIM in Azure)"]

    %% Services
    CAT[catalog-service]
    ORD[order-service]
    INV[inventory-service]
    PAY[payment-service]
    FUL[fulfillment-service]
    NOT[notification-service]
    INT[integration-service]
    KLARNA["Klarna<br/>test mode"]
    CARR["Carrier workflow<br/>(simulated locally)"]
    MAIL["Mail server<br/>(Mailpit locally)"]

    %% Infrastructure
    REDIS[(Redis)]
    KAFKA[(Kafka KRaft)]
    RMQ[(RabbitMQ)]

    %% Sign-in and calls
    SHOP --> SF
    STAFF --> AW
    SF -->|sign in, code + PKCE| KC
    AW -->|sign in, code + PKCE| KC
    SF -->|REST / GraphQL + JWT| GW
    AW -->|REST / GraphQL + JWT| GW
    GW --> CAT & ORD & PAY & FUL

    %% Checkout
    ORD -->|carts| REDIS
    ORD -->|prices: GraphQL| CAT
    ORD -->|ReserveStock: gRPC| INV
    PAY <-->|payment page, capture| KLARNA

    %% Events
    ORD -->|order.placed| KAFKA
    INV -->|stock-reserved / reservation-failed / stock-changed| KAFKA
    PAY -->|payment.authorized / payment.captured / payment.failed| KAFKA
    FUL -->|fulfillment.packed / fulfillment.shipped| KAFKA
    KAFKA --> ORD & INV & PAY & FUL & CAT & NOT

    %% Pick job: order lines and address, then SKUs
    FUL -->|order lines, address| ORD
    FUL -->|SKUs| CAT

    %% Work queues
    FUL <-->|fulfillment.pick| RMQ
    FUL -->|label.request| RMQ
    RMQ -->|label.request| INT
    INT -->|book a label| CARR
    INT -->|label.result| RMQ
    RMQ -->|label.result| FUL

    %% Emails
    NOT <-->|notify.email| RMQ
    NOT -->|address, lines| ORD
    NOT -->|order emails: SMTP| MAIL

    classDef app fill:#E8F5E9,stroke:#2E7D32,color:#000;
    classDef edge fill:#FFF8E1,stroke:#FF8F00,color:#000;
    classDef service fill:#E3F2FD,stroke:#1565C0,color:#000;
    classDef data fill:#F3E5F5,stroke:#7B1FA2,color:#000;
    classDef messaging fill:#FFF3E0,stroke:#EF6C00,color:#000;
    classDef external fill:#ECEFF1,stroke:#455A64,color:#000;

    class SF,AW app;
    class KC,GW edge;
    class CAT,ORD,INV,PAY,FUL,NOT,INT service;
    class REDIS data;
    class KAFKA,RMQ messaging;
    class KLARNA,CARR,MAIL external;
```

Each service also has its own Postgres database (not drawn), which holds its data, its outbox and its processed event IDs.
