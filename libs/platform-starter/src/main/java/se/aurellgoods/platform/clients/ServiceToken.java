package se.aurellgoods.platform.clients;

import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;

/**
 * This service's own client-credentials access token (CLAUDE.md §7), never a user's. The manager caches it and fetches
 * a new one shortly before it expires, so {@link #value()} is cheap. Works outside a web request too (Kafka and
 * RabbitMQ listeners, scheduled jobs).
 */
public class ServiceToken {

    private final OAuth2AuthorizedClientManager manager;
    private final String registrationId;
    private final OAuth2AuthorizeRequest request;

    public ServiceToken(OAuth2AuthorizedClientManager manager, String registrationId) {
        this.manager = manager;
        this.registrationId = registrationId;
        this.request = OAuth2AuthorizeRequest.withClientRegistrationId(registrationId).principal(registrationId).build();
    }

    public String registrationId() {
        return registrationId;
    }

    /** The current access token. Throws if the identity provider gave none, or did not answer in time. */
    public String value() {
        OAuth2AuthorizedClient client = manager.authorize(request);
        if (client == null) {
            throw new IllegalStateException("No access token for " + registrationId);
        }
        return client.getAccessToken().getTokenValue();
    }
}
