create table stock (
    product_id varchar(64) primary key,
    on_hand    integer     not null check (on_hand >= 0),
    reserved   integer     not null default 0 check (reserved >= 0),
    updated_at timestamptz not null default now(),
    -- Overselling is impossible at the database level too.
    constraint stock_reserved_within_on_hand check (reserved <= on_hand)
);

-- One row per order (order_id unique): ReserveStock is idempotent and a retry returns the first result.
create table reservation (
    id         uuid        primary key,
    order_id   varchar(64) not null unique,
    status     varchar(20) not null check (status in ('RESERVED', 'FAILED', 'RELEASED', 'EXPIRED', 'COMMITTED')),
    expires_at timestamptz,
    reason     varchar(200),
    created_at timestamptz not null,
    updated_at timestamptz not null
);

create index reservation_expiring on reservation (expires_at) where status = 'RESERVED';

create table reservation_line (
    reservation_id uuid        not null references reservation (id) on delete cascade,
    product_id     varchar(64) not null,
    quantity       integer     not null check (quantity > 0),
    primary key (reservation_id, product_id)
);

-- Why a FAILED reservation failed, so a retried call can return the same answer.
create table reservation_shortage (
    reservation_id uuid        not null references reservation (id) on delete cascade,
    product_id     varchar(64) not null,
    requested      integer     not null,
    available      integer     not null,
    primary key (reservation_id, product_id)
);
