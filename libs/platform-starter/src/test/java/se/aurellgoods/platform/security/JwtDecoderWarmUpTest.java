package se.aurellgoods.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import se.aurellgoods.platform.testapp.TestIssuer;

class JwtDecoderWarmUpTest {

    @Test
    void loadsTheIssuersKeysSoTheFirstRealTokenNeedsNoRequest() {
        try (TestIssuer issuer = new TestIssuer()) {
            JwtDecoder decoder = PlatformJwtDecoders.fromIssuer(issuer.issuer(), TestIssuer.AUDIENCE);

            assertThat(new JwtDecoderWarmUp(decoder).warmUp()).isTrue();
            List<String> afterWarmUp = issuer.requests();
            assertThat(afterWarmUp).anyMatch(path -> path.endsWith("/.well-known/openid-configuration"))
                    .anyMatch(path -> path.endsWith("/certs"));

            assertThat(decoder.decode(issuer.token("user-1", List.of("customer"))).getSubject()).isEqualTo("user-1");
            assertThat(issuer.requests()).as("keys come from the cache").isEqualTo(afterWarmUp);
        }
    }

    @Test
    void givesUpQuietlyWhenTheIssuerIsUnreachable() {
        JwtDecoder decoder = PlatformJwtDecoders.fromIssuer("http://127.0.0.1:1/realms/unreachable", "shop-api");

        assertThat(new JwtDecoderWarmUp(decoder).warmUp()).isFalse();
    }

    @Test
    void stopsWaitingForASlowIssuerAfterTheTimeout() throws IOException {
        HttpServer slow = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slow.createContext("/", exchange -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        slow.start();
        try {
            JwtDecoder decoder = PlatformJwtDecoders.fromIssuer(
                    "http://127.0.0.1:" + slow.getAddress().getPort() + "/realms/slow", "shop-api");
            long start = System.nanoTime();

            assertThat(new JwtDecoderWarmUp(decoder, Duration.ofMillis(200)).warmUp()).isFalse();
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
        } finally {
            slow.stop(0);
        }
    }

    @Test
    void treatsTheRejectedProbeAsSuccess() {
        JwtDecoder rejecting = token -> {
            assertThat(token).isEqualTo(JwtDecoderWarmUp.PROBE);
            throw new BadJwtException("no matching key");
        };

        assertThat(new JwtDecoderWarmUp(rejecting).warmUp()).isTrue();
    }

    @Test
    void probeIsAnRs256TokenWithAnUnpublishedKeyId() {
        String header = new String(Base64.getUrlDecoder().decode(JwtDecoderWarmUp.PROBE.split("\\.")[0]));

        assertThat(header).isEqualTo("{\"alg\":\"RS256\",\"kid\":\"platform-warm-up\"}");
        assertThat(JwtDecoderWarmUp.PROBE.split("\\.")).hasSize(3);
    }
}
