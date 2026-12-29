package se.aurellgoods.notification.messaging;

import org.springframework.amqp.core.Declarables;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import se.aurellgoods.platform.work.WorkTopology;

/** Declares notify.email with its retry and dead-letter queues (libs/contracts/amqp/README.md). */
@Configuration(proxyBeanMethods = false)
class RabbitTopology {

    @Bean
    Declarables notifyEmailQueues(WorkTopology topology) {
        return new Declarables(topology.consumedQueue(NotifyEmail.QUEUE));
    }
}
