package se.aurellgoods.integration.carrier;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import se.aurellgoods.integration.IntegrationProperties;

/**
 * Books labels through the carrier workflow (libs/contracts/openapi/carrier-workflow.v1.yaml). Exceptions name only the
 * status or the exception class: the URL is a secret and the request holds personal data.
 */
public class WorkflowLabelBooker implements LabelBooker {

    private static final int BAD_REQUEST = 400;
    private static final int REQUEST_TIMEOUT = 408;
    private static final int UNPROCESSABLE = 422;
    private static final int UNAVAILABLE = 503;

    private final RestClient http;
    private final URI url;

    /**
     * Uses the JDK's HttpClient on purpose. HttpURLConnection, behind RestClient's simple request factory, silently
     * sends a POST again when the connection breaks, which could book two labels.
     */
    public WorkflowLabelBooker(IntegrationProperties properties) {
        var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(properties.connectTimeout())
                .build());
        requestFactory.setReadTimeout(properties.readTimeout());
        this.http = RestClient.builder().requestFactory(requestFactory).build();
        this.url = properties.workflowUrl();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Answer(String trackingNumber, String trackingUrl, String labelUrl) {
    }

    @Override
    public Label book(byte[] request) {
        try {
            return http.post().uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(request)
                    .exchange((sent, response) -> {
                        int status = response.getStatusCode().value();
                        if (response.getStatusCode().is2xxSuccessful()) {
                            Answer answer = response.bodyTo(Answer.class);
                            if (answer == null) {
                                throw new OutcomeUnknownException("the carrier workflow answered " + status + " without a label");
                            }
                            return new Label(answer.trackingNumber(), answer.trackingUrl(), answer.labelUrl());
                        }
                        if (status == BAD_REQUEST || status == UNPROCESSABLE) {
                            throw new BookingRefusedException("the carrier workflow refused the request: " + status);
                        }
                        // The contract: any other 4xx except a timeout, and 503, mean that nothing was booked.
                        if (response.getStatusCode().is4xxClientError() && status != REQUEST_TIMEOUT
                                || status == UNAVAILABLE) {
                            throw new NotBookedException("the carrier workflow answered " + status);
                        }
                        throw new OutcomeUnknownException("the carrier workflow answered " + status);
                    });
        } catch (ResourceAccessException e) {
            if (e.getCause() instanceof ConnectException || e.getCause() instanceof HttpConnectTimeoutException) {
                throw new NotBookedException("the carrier workflow cannot be reached");
            }
            throw new OutcomeUnknownException("the carrier workflow did not answer (" + name(e.getCause()) + ")");
        } catch (RestClientException e) {
            throw new OutcomeUnknownException("the carrier workflow's answer cannot be read (" + name(e) + ")");
        }
    }

    private static String name(Throwable e) {
        return e == null ? "no cause" : e.getClass().getSimpleName();
    }
}
