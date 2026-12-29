package se.aurellgoods.integration.label;

import java.util.ArrayList;
import java.util.List;

import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import se.aurellgoods.platform.work.WorkTopology;

/** The label queues (libs/contracts/amqp/README.md): requests are consumed here, results only sent. */
@Configuration(proxyBeanMethods = false)
class LabelQueues {

    static final String REQUEST = "label.request";
    static final String RESULT = "label.result";

    @Bean
    Declarables workTopology(WorkTopology topology) {
        List<Declarable> declarables = new ArrayList<>(topology.consumedQueue(REQUEST));
        declarables.add(WorkTopology.workQueue(RESULT));
        return new Declarables(declarables);
    }
}
