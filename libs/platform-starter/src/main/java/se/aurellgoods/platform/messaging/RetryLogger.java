package se.aurellgoods.platform.messaging;

import lombok.extern.slf4j.Slf4j;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.listener.RetryListener;

/**
 * Spring Kafka logs a failed attempt only as "Record in retry and not yet recovered", without the cause or the record.
 * This logs each one as a warning: the stack trace on the first attempt, then one line per attempt, so a partition that
 * is stuck behind a failing record is visible. The key (the aggregate ID) is logged, never the payload.
 */
@Slf4j
class RetryLogger implements RetryListener {

    @Override
    public void failedDelivery(ConsumerRecord<?, ?> record, Exception ex, int deliveryAttempt) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(ex);
        if (deliveryAttempt == 1) {
            log.warn("Kafka record {}-{}@{} (key {}) failed, retrying with backoff", record.topic(), record.partition(),
                    record.offset(), record.key(), cause);
        } else {
            log.warn("Kafka record {}-{}@{} (key {}) failed attempt {}, retrying with backoff: {}", record.topic(),
                    record.partition(), record.offset(), record.key(), deliveryAttempt, cause.toString());
        }
    }
}
