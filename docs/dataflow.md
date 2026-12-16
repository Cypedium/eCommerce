# DATAFLOW

## Description
1. Example Data Flow
2. The user signs in through a Keycloak Realm.
3. Keycloak issues a JWT token.
4. The API Gateway validates the token.
5. An order is stored in PostgreSQL.
6. An `order.placed` event is published to Kafka.
7. Multiple microservices consume the event.
8. When payment-service publishes `payment.captured`, fulfillment-service creates a pick job in RabbitMQ (`fulfillment.pick`).
9. Warehouse workers process the pick job.
10. Frequently accessed data is cached in Redis.
11. The result is exposed through REST / GraphQL

## Chart
```mermaid
flowchart TB

    %% Identity Layer
    USER([User])
    KC[Keycloak Realm<br/>OAuth2 / OIDC]
    GW[API Gateway]

    %% Services
    OS[Order Service]
    IS[Inventory Service]
    PS[payment-service]
    FS[fulfillment-service]
    NS[Notification Service]

    %% Infrastructure
    PG[(PostgreSQL)]
    REDIS[(Redis)]
    KAFKA[(Kafka KRaft)]
    RMQ[(RabbitMQ)]
    WK[Warehouse workers]

    %% Authentication
    USER -->|Login| KC
    KC -->|JWT Token| USER

    %% API Requests
    USER -->|REST / GraphQL| GW
    GW --> OS

    %% Storage
    OS --> PG

    %% Event Streaming
    OS -->|order.placed| KAFKA

    KAFKA --> IS
    KAFKA -->|order.placed| PS
    PS -->|payment.captured| KAFKA
    KAFKA -->|payment.captured| FS
    KAFKA --> NS

    %% Queue Processing
    FS -->|pick job: fulfillment.pick| RMQ
    RMQ --> WK

    %% Caching
    IS <--> REDIS
    PS <--> REDIS
    NS <--> REDIS

    %% Styles
    classDef identity fill:#E8F5E9,stroke:#2E7D32,color:#000;
    classDef gateway fill:#FFF8E1,stroke:#FF8F00,color:#000;
    classDef service fill:#E3F2FD,stroke:#1565C0,color:#000;
    classDef data fill:#F3E5F5,stroke:#7B1FA2,color:#000;
    classDef messaging fill:#FFF3E0,stroke:#EF6C00,color:#000;

    class KC identity;
    class GW gateway;
    class OS,IS,PS,FS,NS service;
    class PG,REDIS data;
    class KAFKA,RMQ messaging;
```