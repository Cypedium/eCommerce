package se.aurellgoods.payment;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param provider      {@code klarna} (Klarna Playground in test mode) or {@code simulator} (local approve/decline page)
 * @param publicBaseUrl where browsers and Klarna reach this service: the status callback and the simulator page
 * @param timeout       a payment not authorized within this time fails; shorter than order-service's saga timeout and
 *                      inventory-service's reservation (15 minutes), so payment.authorized reaches them in time
 * @param vatRate       Swedish VAT in basis points (2500 = 25%), included in every price; Klarna needs it per line
 * @param workers       threads that call the provider for new saga events, per pod
 * @param sweepWorkers  threads that call the provider for the sweep job, per pod
 * @param klarna        Klarna API settings
 */
@ConfigurationProperties("payment")
public record PaymentProperties(
        @DefaultValue("klarna") String provider,
        @DefaultValue("http://localhost:8104") URI publicBaseUrl,
        @DefaultValue("14m") Duration timeout,
        @DefaultValue("2500") int vatRate,
        @DefaultValue("4") int workers,
        @DefaultValue("2") int sweepWorkers,
        @DefaultValue Klarna klarna) {

    /**
     * @param baseUrl  Klarna's API, the Playground (test mode) by default
     * @param username API username (UID) from the Klarna merchant portal
     * @param password API password; from .env locally, Key Vault in Azure
     */
    public record Klarna(
            @DefaultValue("https://api.playground.klarna.com") URI baseUrl,
            @DefaultValue("") String username,
            @DefaultValue("") String password,
            @DefaultValue("SE") String purchaseCountry,
            @DefaultValue("sv-SE") String locale) {
    }
}
