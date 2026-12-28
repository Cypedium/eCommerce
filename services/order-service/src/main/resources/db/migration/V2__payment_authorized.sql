-- Set when payment.authorized arrives. The saga timeout job leaves such orders alone: the shopper has approved the
-- payment, and payment-service always ends it with payment.captured or payment.failed (ADR 0011).
alter table orders add column payment_authorized_at timestamptz;
