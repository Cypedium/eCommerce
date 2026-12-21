package se.aurellgoods.platform.security;

import java.util.List;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.util.Assert;

/** Builds the JWT decoder: RS256 keys from the issuer's discovery document; issuer, expiry and audience checked. */
public final class PlatformJwtDecoders {

    private PlatformJwtDecoders() {
    }

    /**
     * Lazily resolves the issuer's keys on first use, so a service can start before the IdP is up. A failed attempt is
     * not kept: the next decode tries again. {@link JwtDecoderWarmUp} makes that first use happen during start-up.
     */
    public static JwtDecoder fromIssuer(String issuerUri, String audience) {
        Assert.hasText(issuerUri, "platform.security.issuer-uri must be set");
        Assert.hasText(audience, "platform.security.audience must not be blank");
        return new SupplierJwtDecoder(() -> {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withIssuerLocation(issuerUri).build();
            decoder.setJwtValidator(validator(issuerUri, audience));
            return decoder;
        });
    }

    /** Default validators (expiry, not-before, issuer) plus the audience check. */
    public static OAuth2TokenValidator<Jwt> validator(String issuerUri, String audience) {
        return new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuerUri), audienceValidator(audience));
    }

    public static OAuth2TokenValidator<Jwt> audienceValidator(String audience) {
        return new JwtClaimValidator<List<String>>(JwtClaimNames.AUD, aud -> aud != null && aud.contains(audience));
    }
}
