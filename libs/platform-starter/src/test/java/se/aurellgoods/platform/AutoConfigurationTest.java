package se.aurellgoods.platform;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientAutoConfiguration;
import org.springframework.boot.security.oauth2.client.autoconfigure.servlet.OAuth2ClientWebSecurityAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import se.aurellgoods.platform.security.JwtDecoderWarmUp;
import se.aurellgoods.platform.security.PlatformSecurityAutoConfiguration;
import se.aurellgoods.platform.security.PlatformSecurityProperties;
import se.aurellgoods.platform.web.PlatformExceptionHandler;
import se.aurellgoods.platform.web.PlatformWebAutoConfiguration;

class AutoConfigurationTest {

    private final WebApplicationContextRunner security = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PlatformSecurityAutoConfiguration.class,
                    SecurityAutoConfiguration.class, ServletWebSecurityAutoConfiguration.class));

    private final WebApplicationContextRunner web = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PlatformWebAutoConfiguration.class));

    @Test
    void failsFastWithoutIssuer() {
        security.run(context -> assertThat(context).hasFailed()
                .getFailure().rootCause().hasMessageContaining("platform.security.issuer-uri"));
    }

    @Test
    void audienceDefaultsToShopApi() {
        security.withUserConfiguration(OwnDecoder.class)
                .run(context -> assertThat(context.getBean(PlatformSecurityProperties.class).audience()).isEqualTo("shop-api"));
    }

    @Test
    void serviceCanReplaceTheDecoder() {
        security.withUserConfiguration(OwnDecoder.class)
                .run(context -> assertThat(context.getBean(JwtDecoder.class)).isSameAs(OwnDecoder.DECODER));
    }

    @Test
    void warmsUpTheDecoderTheServiceUses() {
        security.withUserConfiguration(OwnDecoder.class)
                .run(context -> assertThat(context).hasSingleBean(JwtDecoderWarmUp.class));
    }

    /** With a client registration, Spring Boot would answer with a login redirect instead of asking for a token. */
    @Test
    void requestsNeedABearerTokenAlsoInAServiceWithItsOwnClient() {
        security.withConfiguration(AutoConfigurations.of(OAuth2ClientAutoConfiguration.class,
                        OAuth2ClientWebSecurityAutoConfiguration.class, OAuth2ResourceServerAutoConfiguration.class,
                        OAuth2ResourceServerWebSecurityAutoConfiguration.class))
                .withUserConfiguration(OwnDecoder.class)
                .withPropertyValues("spring.security.oauth2.client.registration.a-service.provider=identity",
                        "spring.security.oauth2.client.registration.a-service.client-id=a-service",
                        "spring.security.oauth2.client.registration.a-service.authorization-grant-type=client_credentials",
                        "spring.security.oauth2.client.provider.identity.token-uri=http://identity.test/token")
                .run(context -> assertThat(context).hasSingleBean(ClientRegistrationRepository.class)
                        .getBeanNames(SecurityFilterChain.class).containsExactly("platformSecurityFilterChain"));
    }

    @Test
    void registersExceptionHandler() {
        web.run(context -> assertThat(context).hasSingleBean(PlatformExceptionHandler.class));
    }

    @Test
    void backsOffWhenServiceHasItsOwnHandler() {
        web.withUserConfiguration(OwnHandler.class).run(context -> assertThat(context)
                .doesNotHaveBean(PlatformExceptionHandler.class)
                .hasSingleBean(ResponseEntityExceptionHandler.class));
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnDecoder {
        static final JwtDecoder DECODER = token -> {
            throw new UnsupportedOperationException();
        };

        @Bean
        JwtDecoder jwtDecoder() {
            return DECODER;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnHandler {
        @Bean
        ResponseEntityExceptionHandler ownHandler() {
            return new ResponseEntityExceptionHandler() {
            };
        }
    }
}
