-- ProcessedEventCleanup deletes rows older than the retention period by processed_at.
create index processed_event_processed_at on processed_event (processed_at);
