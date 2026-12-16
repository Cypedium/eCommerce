-- A service-owned table, migrated by the service's own Flyway next to the platform schema.
create table test_order (
    id     uuid primary key,
    status varchar(40) not null
);
