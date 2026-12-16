package se.aurellgoods.platform.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Token settings shared by every service.
 *
 * @param issuerUri OIDC issuer the service trusts, e.g. {@code http://localhost:8080/realms/shop}.
 *                  Required: signing keys are discovered from it, and the {@code iss} claim must match it.
 * @param audience  value the token's {@code aud} claim must contain.
 */
@ConfigurationProperties("platform.security")
public record PlatformSecurityProperties(String issuerUri, @DefaultValue("shop-api") String audience) {
}
