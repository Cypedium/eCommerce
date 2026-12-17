package se.aurellgoods.inventory.grpc;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.grpc.server.security.AuthenticationProcessInterceptor;
import org.springframework.grpc.server.security.GrpcSecurity;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import se.aurellgoods.platform.security.PlatformJwtAuthenticationConverter;

/**
 * gRPC calls carry a client-credentials JWT in the "authorization" metadata (CLAUDE.md §7). The platform's decoder
 * checks signature, issuer, expiry and audience; every method also needs the inventory.reserve scope.
 * Replaces Spring Boot's default interceptor, which would only require authentication.
 */
@Configuration(proxyBeanMethods = false)
class GrpcSecurityConfiguration {

    static final String RESERVE_SCOPE = "SCOPE_inventory.reserve";

    @Bean
    @GlobalServerInterceptor
    AuthenticationProcessInterceptor grpcAuthenticationInterceptor(GrpcSecurity grpc, JwtDecoder jwtDecoder,
            PlatformJwtAuthenticationConverter converter) throws Exception {
        grpc.authorizeRequests(requests -> requests.allRequests().hasAuthority(RESERVE_SCOPE));
        grpc.oauth2ResourceServer(resourceServer -> resourceServer
                .jwt(jwt -> jwt.decoder(jwtDecoder).jwtAuthenticationConverter(converter)));
        return grpc.build();
    }
}
