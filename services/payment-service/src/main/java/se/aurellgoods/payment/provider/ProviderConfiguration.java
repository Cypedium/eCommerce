package se.aurellgoods.payment.provider;

import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import se.aurellgoods.payment.PaymentProperties;
import se.aurellgoods.payment.klarna.KlarnaProvider;
import se.aurellgoods.payment.simulator.SimulatorProvider;
import tools.jackson.databind.json.JsonMapper;

/** {@code payment.provider}: klarna (default) or simulator (local profile without Klarna credentials). */
@Slf4j
@Configuration(proxyBeanMethods = false)
class ProviderConfiguration {

    @Bean
    @ConditionalOnProperty(name = "payment.provider", havingValue = "klarna", matchIfMissing = true)
    PaymentProvider klarnaProvider(PaymentProperties properties, JsonMapper json) {
        if (properties.klarna().username().isBlank() || properties.klarna().password().isBlank()) {
            throw new IllegalStateException(
                    "payment.provider=klarna needs KLARNA_USERNAME and KLARNA_PASSWORD (or set PAYMENT_PROVIDER=simulator)");
        }
        log.info("Payments go to Klarna at {}", properties.klarna().baseUrl());
        return new KlarnaProvider(properties, json);
    }

    @Bean
    @ConditionalOnProperty(name = "payment.provider", havingValue = "simulator")
    SimulatorProvider simulatorProvider(PaymentProperties properties) {
        log.warn("Payments go to the local simulator: no money and no Klarna involved");
        return new SimulatorProvider(properties);
    }
}
