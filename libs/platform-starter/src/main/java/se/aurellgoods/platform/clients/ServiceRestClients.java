package se.aurellgoods.platform.clients;

import java.net.URI;
import java.time.Duration;

import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Builds {@link RestClient}s for calls to other services: connect and read timeouts, and this service's
 * {@link ServiceToken} as the bearer token on every request.
 */
public class ServiceRestClients {

    private final ServiceToken token;
    private final Duration connectTimeout;
    private final Duration readTimeout;

    public ServiceRestClients(ServiceToken token, Duration connectTimeout, Duration readTimeout) {
        this.token = token;
        this.connectTimeout = connectTimeout;
        this.readTimeout = readTimeout;
    }

    /** A client for {@code baseUrl} with the configured timeouts. */
    public RestClient create(URI baseUrl) {
        return create(baseUrl, readTimeout);
    }

    /** A client for {@code baseUrl} with its own read timeout, for a call known to be slower or faster. */
    public RestClient create(URI baseUrl, Duration readTimeout) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        return RestClient.builder()
                .baseUrl(baseUrl.toString())
                .requestFactory(requestFactory)
                .requestInterceptor((request, body, execution) -> {
                    request.getHeaders().set(HttpHeaders.AUTHORIZATION, "Bearer " + token.value());
                    return execution.execute(request, body);
                })
                .build();
    }
}
