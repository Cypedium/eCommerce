package se.aurellgoods.fulfillment.messaging;

import java.util.ArrayList;
import java.util.List;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import se.aurellgoods.fulfillment.FulfillmentProperties;

/**
 * Declares the queues fulfillment-service sends to and consumes from (libs/contracts/amqp/README.md). Work queues have
 * no arguments, so any producer or consumer can declare them identically. A consumed queue also gets its wait queues
 * (one per retry delay) and its dead-letter queue.
 */
@Configuration(proxyBeanMethods = false)
public class RabbitTopology {

    @Bean
    Declarables workTopology(FulfillmentProperties properties) {
        List<Declarable> declarables = new ArrayList<>(exchanges());
        declarables.add(workQueue(WorkQueues.LABEL_REQUEST));
        declarables.addAll(consumedQueue(WorkQueues.PICK, properties.retryDelays().size()));
        declarables.addAll(consumedQueue(WorkQueues.LABEL_RESULT, properties.retryDelays().size()));
        return new Declarables(declarables);
    }

    public static List<Declarable> exchanges() {
        return List.of(retryExchange(), deadLetterExchange());
    }

    /** The queue, its wait queues and its dead-letter queue, with their bindings. */
    public static List<Declarable> consumedQueue(String queue, int waits) {
        List<Declarable> declarables = new ArrayList<>();
        declarables.add(workQueue(queue));
        for (int wait = 1; wait <= waits; wait++) {
            String name = WorkQueues.retryQueue(queue, wait);
            // The delay is each message's expiration, so changing it never conflicts with the declared queue.
            Queue waitQueue = QueueBuilder.durable(name).deadLetterExchange("").deadLetterRoutingKey(queue).build();
            declarables.add(waitQueue);
            declarables.add(bind(waitQueue, retryExchange()));
        }
        Queue deadLetters = QueueBuilder.durable(WorkQueues.deadLetterQueue(queue)).build();
        declarables.add(deadLetters);
        declarables.add(bind(deadLetters, deadLetterExchange()));
        return declarables;
    }

    private static Queue workQueue(String queue) {
        return QueueBuilder.durable(queue).build();
    }

    private static DirectExchange retryExchange() {
        return ExchangeBuilder.directExchange(WorkQueues.RETRY_EXCHANGE).durable(true).build();
    }

    private static DirectExchange deadLetterExchange() {
        return ExchangeBuilder.directExchange(WorkQueues.DEAD_LETTER_EXCHANGE).durable(true).build();
    }

    private static Binding bind(Queue queue, DirectExchange exchange) {
        return BindingBuilder.bind(queue).to(exchange).with(queue.getName());
    }
}
