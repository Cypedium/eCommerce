package se.aurellgoods.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

class PlatformJwtAuthenticationConverterTest {

    private final PlatformJwtAuthenticationConverter converter = new PlatformJwtAuthenticationConverter();

    @Test
    void mapsRolesAndScopesAndUsesSubjectAsName() {
        Jwt jwt = jwt().claim("roles", List.of("admin", "warehouse")).claim("scope", "catalog.read").build();

        var token = converter.convert(jwt);

        assertThat(token.getName()).isEqualTo("user-1");
        assertThat(authorities(token.getAuthorities()))
                .containsExactlyInAnyOrder("SCOPE_catalog.read", "ROLE_admin", "ROLE_warehouse");
    }

    @Test
    void readsEntraStyleScpClaim() {
        Jwt jwt = jwt().claim("scp", List.of("orders.read")).build();

        assertThat(authorities(converter.convert(jwt).getAuthorities())).containsExactly("SCOPE_orders.read");
    }

    @Test
    void tokenWithoutRolesOrScopesHasNoAuthorities() {
        assertThat(converter.convert(jwt().build()).getAuthorities()).isEmpty();
    }

    @Test
    void ignoresBlankRoles() {
        Jwt jwt = jwt().claim("roles", Arrays.asList("customer", " ", "")).build();

        assertThat(authorities(converter.convert(jwt).getAuthorities())).containsExactly("ROLE_customer");
    }

    private static Jwt.Builder jwt() {
        return Jwt.withTokenValue("token").header("alg", "RS256").subject("user-1");
    }

    private static List<String> authorities(java.util.Collection<? extends GrantedAuthority> authorities) {
        return authorities.stream().map(GrantedAuthority::getAuthority).toList();
    }
}
