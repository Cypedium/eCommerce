-- notification-service: which emails were sent. Holds no address, name or content.
-- The processed-event table lives in the platform schema.

create table email_delivery (
    id       uuid        primary key,
    order_id uuid        not null,
    type     varchar(30) not null check (type in ('ORDER_CONFIRMED', 'ORDER_SHIPPED')),
    sent_at  timestamptz not null,
    -- An order gets each email once.
    unique (order_id, type)
);
