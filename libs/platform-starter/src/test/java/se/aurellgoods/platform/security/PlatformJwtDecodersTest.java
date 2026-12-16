package se.aurellgoods.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class PlatformJwtDecodersTest {

    private static final String ISSUER = "http://localhost:8080/realms/shop";

    @Test
    void acceptsTokenWhoseAudienceContainsTheApi() {
        var result = PlatformJwtDecoders.validator(ISSUER, "shop-api").validate(jwt(List.of("account", "shop-api")));

        assertThat(result.hasErrors()).isFalse();
    }

    @Test
    void rejectsTokenForAnotherAudience() {
        assertThat(PlatformJwtDecoders.audienceValidator("shop-api").validate(jwt(List.of("account"))).hasErrors()).isTrue();
    }

    @Test
    void rejectsTokenWithoutAudience() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").subject("user-1").build();

        assertThat(PlatformJwtDecoders.audienceValidator("shop-api").validate(jwt).hasErrors()).isTrue();
    }

    @Test
    void requiresIssuerAndAudience() {
        assertThatIllegalArgumentException().isThrownBy(() -> PlatformJwtDecoders.fromIssuer(" ", "shop-api"))
                .withMessageContaining("issuer-uri");
        assertThatIllegalArgumentException().isThrownBy(() -> PlatformJwtDecoders.fromIssuer(ISSUER, ""))
                .withMessageContaining("audience");
    }

    @Test
    void buildsLazilyWithoutContactingTheIssuer() {
        assertThat(PlatformJwtDecoders.fromIssuer("http://127.0.0.1:1/realms/unreachable", "shop-api")).isNotNull();
    }

    private static Jwt jwt(List<String> audience) {
        Instant now = Instant.now();
        return Jwt.withTokenValue("t").header("alg", "RS256").issuer(ISSUER).subject("user-1").audience(audience)
                .issuedAt(now).expiresAt(now.plusSeconds(60)).build();
    }
}
