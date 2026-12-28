-- The shopper's approval at the provider, stored before we ask for the authorized order and removed once we know how that
-- went. Still set on a FAILED payment: the provider may hold an authorization nobody will use, and the sweep job cancels
-- it (ADR 0005). Never logged or returned by the API.
alter table payment add column authorization_token text;

create index payment_authorization_unsettled on payment (created_at) where authorization_token is not null;
