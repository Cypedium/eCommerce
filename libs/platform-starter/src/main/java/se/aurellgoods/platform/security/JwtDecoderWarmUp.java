package se.aurellgoods.platform.security;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;

import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * Loads the issuer's discovery document and signing keys while the service starts, so the first request does not pay
 * for them (about 0.4 s on a cold JVM, more on a busy machine). On a gRPC call that time counts against the caller's
 * deadline, as with order-service's ReserveStock at checkout.
 * <p>
 * Runs on {@link ApplicationStartedEvent}: after the context is up, before the service reports ready. It sends a
 * probe token through the decoder: RS256 with a key ID no issuer publishes, so the decoder fetches the keys and then
 * rejects the probe. A service still starts when the issuer is unreachable or slow: the warm-up gives up after
 * {@link #TIMEOUT}, and the decoder loads the keys on the first request instead, as it would without this class.
 */
@Slf4j
public class JwtDecoderWarmUp implements ApplicationListener<ApplicationStartedEvent> {

    static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** Header {"alg":"RS256","kid":"platform-warm-up"}, empty claims, a signature that matches nothing. */
    static final String PROBE = encode("{\"alg\":\"RS256\",\"kid\":\"platform-warm-up\"}") + "." + encode("{}") + "."
            + encode("warm-up");

    private final JwtDecoder decoder;
    private final Duration timeout;

    public JwtDecoderWarmUp(JwtDecoder decoder) {
        this(decoder, TIMEOUT);
    }

    JwtDecoderWarmUp(JwtDecoder decoder, Duration timeout) {
        this.decoder = decoder;
        this.timeout = timeout;
    }

    @Override
    public void onApplicationEvent(ApplicationStartedEvent event) {
        warmUp();
    }

    /** True when the keys were loaded within the timeout. Never throws. */
    boolean warmUp() {
        long start = System.nanoTime();
        AtomicBoolean loaded = new AtomicBoolean();
        Thread worker = Thread.ofVirtual().name("jwt-decoder-warm-up").start(() -> loaded.set(probe()));
        try {
            if (!worker.join(timeout)) {
                log.info("The issuer did not answer within {} s; the first request loads its signing keys",
                        timeout.toSeconds());
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (loaded.get()) {
            log.info("Loaded the issuer's signing keys in {} ms", Duration.ofNanos(System.nanoTime() - start).toMillis());
        }
        return loaded.get();
    }

    private boolean probe() {
        try {
            decoder.decode(PROBE);
            return true;
        } catch (BadJwtException expected) {
            // The keys were fetched and do not match the probe's key ID.
            return true;
        } catch (RuntimeException e) {
            // Issuer unreachable or its keys unreadable. The decoder does not keep the failure and tries again on the
            // first request.
            log.info("Could not load the issuer's signing keys at start-up ({}); the first request loads them",
                    e.getClass().getSimpleName());
            return false;
        }
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
