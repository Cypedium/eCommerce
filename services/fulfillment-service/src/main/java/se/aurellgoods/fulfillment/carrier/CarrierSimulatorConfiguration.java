package se.aurellgoods.fulfillment.carrier;

import org.springframework.amqp.core.Declarables;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.fulfillment.FulfillmentProperties;
import se.aurellgoods.fulfillment.messaging.RabbitTopology;
import se.aurellgoods.fulfillment.messaging.WorkPublisher;
import se.aurellgoods.fulfillment.messaging.WorkQueues;
import se.aurellgoods.fulfillment.messaging.WorkRunner;

/** The carrier simulator and the retry queues of label.request, which it consumes. Local profile only. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "fulfillment.carrier-simulator", havingValue = "true")
class CarrierSimulatorConfiguration {

    @Bean
    Declarables labelRequestRetries(FulfillmentProperties properties) {
        return new Declarables(RabbitTopology.consumedQueue(WorkQueues.LABEL_REQUEST, properties.retryDelays().size()));
    }

    @Bean
    CarrierSimulator carrierSimulator(WorkRunner runner, WorkPublisher publisher, JsonMapper jsonMapper) {
        return new CarrierSimulator(runner, publisher, jsonMapper);
    }
}
