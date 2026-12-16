-- Platform tables, migrated by PlatformSchema into the "platform" schema of every service database.
-- Service migrations (db/migration) never touch this schema.

-- Transactional outbox: written in the same transaction as the state change, published by OutboxRelay.
create table outbox (
    seq          bigint generated always as identity primary key,
    id           uuid         not null unique,
    topic        varchar(249) not null,
    message_key  varchar(200) not null,
    event_type   varchar(200) not null,
    payload      json         not null, -- json, not jsonb: validated but sent byte-for-byte as written
    occurred_at  timestamptz  not null,
    published_at timestamptz
);

create index outbox_unpublished on outbox (seq) where published_at is null;
create index outbox_published_at on outbox (published_at) where published_at is not null;

-- Idempotent consumers: one row per (consumer, event) already handled.
create table processed_event (
    consumer     varchar(200) not null,
    event_id     uuid         not null,
    processed_at timestamptz  not null default now(),
    primary key (consumer, event_id)
);
