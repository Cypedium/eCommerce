package se.aurellgoods.platform.security;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Token settings shared by every service.
 *
 * @param issuerUri OIDC issuer the service trusts, e.g. {@code http://localhost:8080/realms/shop}.
 *                  Required: signing keys are discovered from it, and the {@code iss} claim must match it.
 * @param audience  value the token's {@code aud} claim must contain.
 * @param publicPaths path patterns that need no token, e.g. a payment provider's webhook. Each one must check its
 *                  caller another way (CLAUDE.md §7). Empty by default.
 */
@ConfigurationProperties("platform.security")
public record PlatformSecurityProperties(String issuerUri, @DefaultValue("shop-api") String audience,
        @DefaultValue List<String> publicPaths) {
}
