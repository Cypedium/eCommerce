-- fulfillment-service: pick jobs for the warehouse and shipments (libs/contracts/openapi/fulfillment-service.v1.yaml).
-- The outbox and processed-event tables live in the platform schema.

create table pick_job (
    id               uuid         primary key,
    order_id         uuid         not null unique,
    order_number     varchar(20)  not null,
    status           varchar(20)  not null check (status in ('OPEN', 'CLAIMED', 'PACKED')),
    claimed_by       varchar(255),             -- the warehouse worker's sub
    claimed_at       timestamptz,
    packed_at        timestamptz,
    -- Shipping address: personal data, for the packing slip and the carrier label only.
    ship_full_name   varchar(120) not null,
    ship_street      varchar(200) not null,
    ship_postal_code varchar(6)   not null,
    ship_city        varchar(100) not null,
    ship_country     varchar(2)   not null,
    ship_email       varchar(254) not null,
    ship_phone       varchar(30),
    created_at       timestamptz  not null,
    updated_at       timestamptz  not null
);

-- The warehouse queue shows only jobs still to be packed, oldest first.
create index pick_job_queue on pick_job (created_at) where status in ('OPEN', 'CLAIMED');

create table pick_job_line (
    pick_job_id uuid         not null references pick_job (id) on delete cascade,
    line_no     int          not null,
    product_id  varchar(64)  not null,
    sku         varchar(64)  not null,
    name        varchar(300) not null,
    quantity    int          not null check (quantity > 0),
    primary key (pick_job_id, line_no)
);

create table shipment (
    order_id        uuid          primary key references pick_job (order_id),
    pick_job_id     uuid          not null references pick_job (id),
    carrier         varchar(40)   not null,
    tracking_number varchar(64)   not null,
    tracking_url    varchar(2000),
    label_url       varchar(2000),
    shipped_at      timestamptz   not null
);
