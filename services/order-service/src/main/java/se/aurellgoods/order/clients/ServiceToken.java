package se.aurellgoods.order.clients;

import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;

/**
 * order-service's own client-credentials access token (CLAUDE.md §7), for calls to catalog-service and
 * inventory-service. The manager caches it and fetches a new one shortly before it expires.
 */
public class ServiceToken {

    public static final String REGISTRATION_ID = "order-service";

    private final OAuth2AuthorizedClientManager manager;
    private final OAuth2AuthorizeRequest request = OAuth2AuthorizeRequest.withClientRegistrationId(REGISTRATION_ID)
            .principal(REGISTRATION_ID).build();

    public ServiceToken(OAuth2AuthorizedClientManager manager) {
        this.manager = manager;
    }

    public String value() {
        OAuth2AuthorizedClient client = manager.authorize(request);
        if (client == null) {
            throw new IllegalStateException("No access token for " + REGISTRATION_ID);
        }
        return client.getAccessToken().getTokenValue();
    }
}
