package se.aurellgoods.platform.work;

import java.util.ArrayList;
import java.util.List;

import lombok.RequiredArgsConstructor;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;

/**
 * The queues behind {@link WorkPublisher} and {@link WorkRunner} (libs/contracts/amqp/README.md). A service declares, in
 * a {@code Declarables} bean, each queue it consumes with {@link #consumedQueue} and each queue it only sends to with
 * {@link #workQueue}. The starter declares the two exchanges.
 */
@RequiredArgsConstructor
public class WorkTopology {

    public static final String RETRY_EXCHANGE = "work.retry";
    public static final String DEAD_LETTER_EXCHANGE = "work.dead-letter";
    public static final String ATTEMPT_HEADER = "x-attempt";
    public static final String FAILURE_HEADER = "x-failure";

    private final WorkProperties properties;

    public static String retryQueue(String queue, int wait) {
        return queue + ".retry." + wait;
    }

    public static String deadLetterQueue(String queue) {
        return queue + ".dlq";
    }

    /** Without arguments, so any producer or consumer can declare it identically. */
    public static Queue workQueue(String queue) {
        return QueueBuilder.durable(queue).build();
    }

    /** The queue, its wait queues (one per retry delay) and its dead-letter queue, with their bindings. */
    public List<Declarable> consumedQueue(String queue) {
        List<Declarable> declarables = new ArrayList<>();
        declarables.add(workQueue(queue));
        for (int wait = 1; wait <= properties.retryDelays().size(); wait++) {
            // The delay is each message's expiration, so changing it never conflicts with the declared queue.
            Queue waitQueue = QueueBuilder.durable(retryQueue(queue, wait))
                    .deadLetterExchange("").deadLetterRoutingKey(queue).build();
            declarables.add(waitQueue);
            declarables.add(bind(waitQueue, retryExchange()));
        }
        Queue deadLetters = QueueBuilder.durable(deadLetterQueue(queue)).build();
        declarables.add(deadLetters);
        declarables.add(bind(deadLetters, deadLetterExchange()));
        return declarables;
    }

    static List<Declarable> exchanges() {
        return List.of(retryExchange(), deadLetterExchange());
    }

    private static DirectExchange retryExchange() {
        return ExchangeBuilder.directExchange(RETRY_EXCHANGE).durable(true).build();
    }

    private static DirectExchange deadLetterExchange() {
        return ExchangeBuilder.directExchange(DEAD_LETTER_EXCHANGE).durable(true).build();
    }

    private static Binding bind(Queue queue, DirectExchange exchange) {
        return BindingBuilder.bind(queue).to(exchange).with(queue.getName());
    }
}
