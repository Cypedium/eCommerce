-- payment-service: one payment per order, taken through Klarna in test mode (libs/contracts/openapi/payment-service.v1.yaml).
-- The outbox and processed-event tables live in the platform schema.

create table payment (
    id                  uuid          primary key,
    order_id            uuid          not null unique,
    order_number        varchar(20)   not null,
    customer_id         varchar(255)  not null,
    amount              bigint        not null check (amount >= 0),
    currency            varchar(3)    not null,
    return_url          varchar(2000) not null,
    status              varchar(20)   not null
        check (status in ('PENDING', 'AWAITING_SHOPPER', 'AUTHORIZED', 'CAPTURED', 'FAILED')),
    failure_reason      varchar(20)
        check (failure_reason in ('DECLINED', 'CANCELLED', 'EXPIRED', 'REJECTED', 'ERROR')),
    provider            varchar(20)   not null,
    provider_session_id varchar(255),
    redirect_url        varchar(2000),
    provider_order_id   varchar(255),
    callback_token      varchar(64)   not null,  -- secret part of the status callback URL
    order_placed_at     timestamptz   not null,  -- order.placed placedAt: the payment deadline counts from here
    created_at          timestamptz   not null,
    updated_at          timestamptz   not null,
    captured_at         timestamptz
);

-- The sweep job looks only at payments that can still move.
create index payment_open on payment (created_at) where status in ('PENDING', 'AWAITING_SHOPPER', 'AUTHORIZED');

create table payment_line (
    payment_id  uuid         not null references payment (id) on delete cascade,
    line_no     int          not null,
    product_id  varchar(64)  not null,
    name        varchar(300) not null,
    quantity    int          not null check (quantity >= 1),
    unit_amount bigint       not null check (unit_amount >= 0),
    primary key (payment_id, line_no)
);

-- inventory.stock-reserved may arrive before or after order.placed; capture waits for both.
create table reserved_order (
    order_id    uuid        primary key,
    reserved_at timestamptz not null
);
