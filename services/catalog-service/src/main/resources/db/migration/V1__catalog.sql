create table category (
    id   varchar(64)  primary key,
    slug varchar(100) not null unique,
    name varchar(200) not null
);

create sequence product_number_seq start with 10000;

create table product (
    id                varchar(64)   primary key,
    slug              varchar(200)  not null unique,
    sku               varchar(64)   not null unique,
    name              varchar(200)  not null,
    description       varchar(4000) not null,
    -- List price in minor units (öre). The shopper pays this less discount_percent, rounded to whole kronor.
    list_price_amount integer       not null check (list_price_amount >= 0),
    currency          varchar(3)    not null,
    discount_percent  integer       check (discount_percent between 1 and 99),
    -- Kept in sync from inventory.stock-changed; stock_updated_at is the occurred-at of the last applied event.
    stock_available   integer       not null default 0 check (stock_available >= 0),
    stock_updated_at  timestamptz,
    created_at        timestamptz   not null default now(),
    updated_at        timestamptz   not null default now(),
    version           bigint        not null default 0
);

create index product_created_at on product (created_at, id);

create table product_category (
    product_id  varchar(64) not null references product (id) on delete cascade,
    category_id varchar(64) not null references category (id),
    primary key (product_id, category_id)
);

create index product_category_category on product_category (category_id);

create table product_image (
    product_id         varchar(64)   not null references product (id) on delete cascade,
    position           integer       not null,
    url                varchar(2000) not null,
    alt                varchar(300)  not null,
    credit_creator     varchar(300),
    credit_license     varchar(100),
    credit_license_url varchar(2000),
    credit_source_url  varchar(2000),
    primary key (product_id, position)
);

create table product_attribute (
    product_id varchar(64)  not null references product (id) on delete cascade,
    position   integer      not null,
    name       varchar(100) not null,
    value      varchar(300) not null,
    primary key (product_id, position)
);
