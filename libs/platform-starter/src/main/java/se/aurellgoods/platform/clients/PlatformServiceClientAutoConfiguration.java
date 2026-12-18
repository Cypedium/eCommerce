package se.aurellgoods.platform.clients;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.util.StringUtils;

/**
 * For services that call other services: with the OAuth2 client on the classpath and a client registration
 * configured, provides {@link ServiceToken} and {@link ServiceRestClients}.
 */
@AutoConfiguration(after = OAuth2ClientAutoConfiguration.class)
@ConditionalOnClass(OAuth2AuthorizedClientManager.class)
@ConditionalOnBean({ClientRegistrationRepository.class, OAuth2AuthorizedClientService.class})
@EnableConfigurationProperties(ServiceClientProperties.class)
public class PlatformServiceClientAutoConfiguration {

    /** Client credentials only, and not tied to a web request, so listeners and jobs can use it. */
    @Bean
    @ConditionalOnMissingBean
    OAuth2AuthorizedClientManager serviceTokenManager(ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService authorizedClients) {
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder().clientCredentials().build());
        return manager;
    }

    /** Fails at startup, not on the first call, if the registration is missing. */
    @Bean
    @ConditionalOnMissingBean
    ServiceToken serviceToken(OAuth2AuthorizedClientManager serviceTokenManager,
            ClientRegistrationRepository registrations, ServiceClientProperties properties, Environment environment) {
        String registrationId = StringUtils.hasText(properties.registrationId())
                ? properties.registrationId()
                : environment.getProperty("spring.application.name");
        if (!StringUtils.hasText(registrationId) || registrations.findByRegistrationId(registrationId) == null) {
            throw new IllegalStateException("No client registration '" + registrationId
                    + "': set spring.security.oauth2.client.registration.<id> with id spring.application.name,"
                    + " or platform.service-client.registration-id");
        }
        return new ServiceToken(serviceTokenManager, registrationId);
    }

    @Bean
    @ConditionalOnMissingBean
    ServiceRestClients serviceRestClients(ServiceToken serviceToken, ServiceClientProperties properties) {
        return new ServiceRestClients(serviceToken, properties.connectTimeout(), properties.readTimeout());
    }
}
