package se.aurellgoods.platform;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;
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
