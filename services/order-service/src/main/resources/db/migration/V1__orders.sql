-- order-service: orders and their status history (libs/contracts/openapi/order-service.v1.yaml).
-- Carts live in Redis. The outbox and processed-event tables live in the platform schema.

create sequence order_number_seq start with 100001;

create table orders (
    id               uuid         primary key,  -- derived from (customer, Idempotency-Key), see ADR 0004
    number           varchar(20)  not null unique,
    customer_id      varchar(255) not null,
    customer_email   varchar(254) not null,
    status           varchar(20)  not null
        check (status in ('PLACED', 'STOCK_RESERVED', 'PAYMENT_CAPTURED', 'PACKED', 'SHIPPED', 'PAYMENT_FAILED', 'CANCELLED')),
    total_amount     bigint       not null check (total_amount >= 0),
    currency         varchar(3)   not null,
    ship_full_name   varchar(120) not null,
    ship_street      varchar(200) not null,
    ship_postal_code varchar(6)   not null,
    ship_city        varchar(100) not null,
    ship_country     varchar(2)   not null,
    ship_email       varchar(254) not null,
    ship_phone       varchar(30),
    return_url       varchar(2000) not null,
    tracking_number  varchar(64),
    tracking_url     varchar(2000),
    created_at       timestamptz  not null,
    updated_at       timestamptz  not null
);

create index orders_by_customer on orders (customer_id, created_at desc);
create index orders_by_created on orders (created_at desc);
-- The saga timeout job looks only at orders still waiting for payment.
create index orders_awaiting_payment on orders (updated_at) where status in ('PLACED', 'STOCK_RESERVED');

create table order_line (
    order_id    uuid         not null references orders (id) on delete cascade,
    line_no     int          not null,
    product_id  varchar(64)  not null,
    name        varchar(300) not null,
    quantity    int          not null check (quantity between 1 and 99),
    unit_amount bigint       not null check (unit_amount >= 0),
    primary key (order_id, line_no)
);

create table order_history (
    order_id uuid        not null references orders (id) on delete cascade,
    seq      int         not null,
    status   varchar(20) not null,
    at       timestamptz not null,
    detail   varchar(300),
    primary key (order_id, seq)
);
