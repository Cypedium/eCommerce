package se.aurellgoods.integration.carrier;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import se.aurellgoods.integration.IntegrationProperties;

/** Chooses who books the labels (integration.carrier). */
@Configuration(proxyBeanMethods = false)
class CarrierConfiguration {

    @Bean
    LabelBooker labelBooker(IntegrationProperties properties) {
        return switch (properties.carrier()) {
            case WORKFLOW -> new WorkflowLabelBooker(properties);
            case SIMULATOR -> new SimulatedLabelBooker();
        };
    }
}
