package se.aurellgoods.fulfillment.messaging;

import java.util.ArrayList;
import java.util.List;

import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import se.aurellgoods.platform.work.WorkTopology;

/** Declares the queues fulfillment-service sends to and consumes from (libs/contracts/amqp/README.md). */
@Configuration(proxyBeanMethods = false)
public class RabbitTopology {

    @Bean
    Declarables workTopology(WorkTopology topology) {
        List<Declarable> declarables = new ArrayList<>();
        declarables.add(WorkTopology.workQueue(WorkQueues.LABEL_REQUEST));
        declarables.addAll(topology.consumedQueue(WorkQueues.PICK));
        declarables.addAll(topology.consumedQueue(WorkQueues.LABEL_RESULT));
        return new Declarables(declarables);
    }
}
