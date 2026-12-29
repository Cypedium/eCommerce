-- integration-service: the label booking of each order. Holds no address, name or content.
-- The platform tables live in the platform schema.

create table label_booking (
    order_id        uuid        primary key,  -- at most one label per order
    status          varchar(20) not null check (status in ('BOOKING', 'BOOKED', 'UNKNOWN')),
    carrier         varchar(40) not null,
    tracking_number varchar(64),
    tracking_url    varchar(2000),
    label_url       varchar(2000),
    started_at      timestamptz not null,
    booked_at       timestamptz,
    check (status <> 'BOOKED' or (tracking_number is not null and booked_at is not null))
);
