package se.aurellgoods.platform.clients;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Calls from this service to another service, with this service's own client-credentials token (CLAUDE.md §7).
 *
 * @param registrationId the {@code spring.security.oauth2.client.registration.<id>} to get the token with. Empty means
 *                       {@code spring.application.name}.
 * @param connectTimeout how long {@link ServiceRestClients} and the token request wait for a connection
 * @param readTimeout    how long {@link ServiceRestClients} and the token request wait for an answer
 */
@ConfigurationProperties("platform.service-client")
public record ServiceClientProperties(
        String registrationId,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("3s") Duration readTimeout) {

    public ServiceClientProperties {
        if (connectTimeout.isNegative() || connectTimeout.isZero()) {
            throw new IllegalArgumentException("platform.service-client.connect-timeout must be positive");
        }
        if (readTimeout.isNegative() || readTimeout.isZero()) {
            throw new IllegalArgumentException("platform.service-client.read-timeout must be positive");
        }
    }
}
