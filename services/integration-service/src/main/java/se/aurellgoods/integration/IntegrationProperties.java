package se.aurellgoods.integration;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * integration-service settings (application.yml).
 *
 * @param carrier        who books the labels
 * @param workflowUrl    the carrier workflow's trigger URL. A Logic App's URL contains its access signature, so it is a
 *                       secret: never logged
 * @param connectTimeout for the workflow
 * @param readTimeout    how long to wait for the workflow's answer. After that the outcome is unknown
 * @param bookingWindow  a booking without an outcome is taken to be in progress for this long. Must be longer than the
 *                       two timeouts together
 */
@ConfigurationProperties("integration")
public record IntegrationProperties(
        @DefaultValue("workflow") Carrier carrier,
        URI workflowUrl,
        @DefaultValue("5s") Duration connectTimeout,
        @DefaultValue("30s") Duration readTimeout,
        @DefaultValue("50s") Duration bookingWindow) {

    /** The simulator is for local use only. */
    public enum Carrier {
        WORKFLOW, SIMULATOR
    }

    public IntegrationProperties {
        if (carrier == Carrier.WORKFLOW && (workflowUrl == null || !workflowUrl.isAbsolute())) {
            throw new IllegalArgumentException("integration.workflow-url must be set when integration.carrier is workflow");
        }
        if (bookingWindow.compareTo(connectTimeout.plus(readTimeout)) <= 0) {
            throw new IllegalArgumentException("integration.booking-window must be longer than both timeouts together");
        }
    }
}
