package se.aurellgoods.platform.security;

import org.springframework.boot.actuate.autoconfigure.web.server.ManagementPortType;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Makes a servlet service an OAuth2 resource server (CLAUDE.md §7): every request needs a valid bearer token,
 * sessions are stateless, roles and scopes are mapped to authorities, and {@code @PreAuthorize} is enabled.
 * The only exception is the health endpoint (Kubernetes probes), and only when it is served on a separate
 * management port ({@code management.server.port}) that is not exposed outside the cluster.
 * A service that needs a different rule (e.g. the signature-checked Klarna webhook) declares its own
 * {@link SecurityFilterChain}; the other beans still apply.
 * <p>
 * Spring Boot adds its own filter chain when it finds none, so every auto-configuration that can do so must come later.
 * One of them turns requests into login redirects in services that have an OAuth2 client for their own calls. It is
 * listed by name because that dependency is optional.
 */
@AutoConfiguration(before = {
        SecurityAutoConfiguration.class,
        ServletWebSecurityAutoConfiguration.class,
        UserDetailsServiceAutoConfiguration.class,
        ManagementWebSecurityAutoConfiguration.class,
        OAuth2ResourceServerAutoConfiguration.class,
        OAuth2ResourceServerWebSecurityAutoConfiguration.class
}, beforeName = "org.springframework.boot.security.oauth2.client.autoconfigure.servlet.OAuth2ClientWebSecurityAutoConfiguration")
@ConditionalOnWebApplication(type = Type.SERVLET)
@EnableConfigurationProperties(PlatformSecurityProperties.class)
@EnableMethodSecurity
public class PlatformSecurityAutoConfiguration {

    static final String HEALTH_ENDPOINT = "health";

    @Bean
    @ConditionalOnMissingBean
    JwtDecoder platformJwtDecoder(PlatformSecurityProperties properties) {
        return PlatformJwtDecoders.fromIssuer(properties.issuerUri(), properties.audience());
    }

    /** Loads the issuer's keys during start-up instead of on the first request; see {@link JwtDecoderWarmUp}. */
    @Bean
    @ConditionalOnMissingBean
    JwtDecoderWarmUp platformJwtDecoderWarmUp(JwtDecoder jwtDecoder) {
        return new JwtDecoderWarmUp(jwtDecoder);
    }

    @Bean
    @ConditionalOnMissingBean
    PlatformJwtAuthenticationConverter platformJwtAuthenticationConverter() {
        return new PlatformJwtAuthenticationConverter();
    }

    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain.class)
    SecurityFilterChain platformSecurityFilterChain(HttpSecurity http, JwtDecoder jwtDecoder,
            PlatformJwtAuthenticationConverter converter, PlatformSecurityProperties properties, Environment environment)
            throws Exception {
        boolean internalManagementPort = ManagementPortType.get(environment) == ManagementPortType.DIFFERENT;
        http.authorizeHttpRequests(requests -> {
                    if (internalManagementPort) {
                        requests.requestMatchers(EndpointRequest.to(HEALTH_ENDPOINT)).permitAll();
                    }
                    if (!properties.publicPaths().isEmpty()) {
                        requests.requestMatchers(properties.publicPaths().toArray(String[]::new)).permitAll();
                    }
                    requests.anyRequest().authenticated();
                })
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(ProblemResponses.authenticationEntryPoint())
                        .accessDeniedHandler(ProblemResponses.accessDeniedHandler()))
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .authenticationEntryPoint(ProblemResponses.authenticationEntryPoint())
                        .accessDeniedHandler(ProblemResponses.accessDeniedHandler())
                        .jwt(jwt -> jwt.decoder(jwtDecoder).jwtAuthenticationConverter(converter)));
        return http.build();
    }
}
