package se.aurellgoods.platform.clients;

import java.net.http.HttpClient;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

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
            OAuth2AuthorizedClientService authorizedClients, ServiceClientProperties properties) {
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(credentials -> credentials.accessTokenResponseClient(tokenClient(properties))).build());
        return manager;
    }

    /**
     * Spring Security's own token client, plus timeouts. It has none, so an identity provider that accepts the
     * connection but never answers would block every caller for good.
     */
    private static RestClientClientCredentialsTokenResponseClient tokenClient(ServiceClientProperties properties) {
        var requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build());
        requestFactory.setReadTimeout(properties.readTimeout());
        var client = new RestClientClientCredentialsTokenResponseClient();
        client.setRestClient(RestClient.builder()
                .requestFactory(requestFactory)
                .configureMessageConverters(converters -> converters
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                .build());
        return client;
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
