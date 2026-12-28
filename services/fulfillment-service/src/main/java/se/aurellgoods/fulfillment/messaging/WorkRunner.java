package se.aurellgoods.fulfillment.messaging;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.stereotype.Component;

import se.aurellgoods.fulfillment.FulfillmentProperties;

/**
 * Runs a RabbitMQ work item with the platform's retry rule (CLAUDE.md §6). On failure the item is copied to its next
 * wait queue with a growing delay, or to its dead-letter queue after the last attempt or a {@link PermanentFailure},
 * and only then acknowledged. Copies keep the original body and properties; only the exception's class is recorded.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkRunner {

    private final WorkPublisher publisher;
    private final FulfillmentProperties properties;

    public void run(Message message, Consumer<Message> work) {
        String queue = message.getMessageProperties().getConsumerQueue();
        int attempt = attempt(message);
        try {
            work.accept(message);
        } catch (PermanentFailure e) {
            log.warn("{} message {} cannot be processed: {}", queue, messageId(message), e.getMessage());
            deadLetter(queue, message, e);
        } catch (RuntimeException e) {
            List<Duration> delays = properties.retryDelays();
            if (attempt <= delays.size()) {
                log.info("{} message {} failed on attempt {} ({}); retrying in {}", queue, messageId(message), attempt,
                        e.getClass().getSimpleName(), delays.get(attempt - 1));
                Message copy = MessageBuilder.fromClonedMessage(message)
                        .setHeader(WorkQueues.ATTEMPT_HEADER, attempt + 1)
                        .setExpiration(Long.toString(delays.get(attempt - 1).toMillis()))
                        .build();
                publisher.confirmed(WorkQueues.RETRY_EXCHANGE, WorkQueues.retryQueue(queue, attempt), copy);
            } else {
                log.error("{} message {} failed {} times ({}); moved to the dead-letter queue", queue,
                        messageId(message), attempt, e.getClass().getSimpleName());
                deadLetter(queue, message, e);
            }
        }
    }

    /** Without the attempt count: an item that an operator moves back gets all its attempts again. */
    private void deadLetter(String queue, Message message, RuntimeException cause) {
        Message copy = MessageBuilder.fromClonedMessage(message)
                .removeHeader(WorkQueues.ATTEMPT_HEADER)
                .setHeader(WorkQueues.FAILURE_HEADER, cause.getClass().getSimpleName())
                .build();
        publisher.confirmed(WorkQueues.DEAD_LETTER_EXCHANGE, WorkQueues.deadLetterQueue(queue), copy);
    }

    private static int attempt(Message message) {
        Object header = message.getMessageProperties().getHeaders().get(WorkQueues.ATTEMPT_HEADER);
        return header instanceof Number number ? number.intValue() : 1;
    }

    private static String messageId(Message message) {
        return String.valueOf(message.getMessageProperties().getMessageId());
    }
}
