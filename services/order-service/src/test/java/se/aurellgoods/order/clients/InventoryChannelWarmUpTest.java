package se.aurellgoods.order.clients;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;

import io.grpc.ConnectivityState;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.InsecureServerCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import se.aurellgoods.contracts.inventory.v1.InventoryServiceGrpc;
import se.aurellgoods.platform.clients.ServiceToken;

class InventoryChannelWarmUpTest {

    private final ServiceToken token = mock(ServiceToken.class);
    private Server server;
    private ManagedChannel channel;

    @AfterEach
    void stop() {
        if (channel != null) {
            channel.shutdownNow();
        }
        if (server != null) {
            server.shutdownNow();
        }
    }

    @Test
    void fetchesTheTokenAndConnectsTheChannel() throws IOException {
        channel = channelTo(startServer());

        assertThat(new InventoryChannelWarmUp(channel, token).warmUp()).isTrue();
        assertThat(channel.getState(false)).isEqualTo(ConnectivityState.READY);
        verify(token).value();
    }

    @Test
    void connectsEvenWithoutAToken() throws IOException {
        when(token.value()).thenThrow(new IllegalStateException("identity provider down"));
        channel = channelTo(startServer());

        assertThat(new InventoryChannelWarmUp(channel, token).warmUp()).isTrue();
        assertThat(channel.getState(false)).isEqualTo(ConnectivityState.READY);
    }

    @Test
    void leavesTheChannelIdleWhenInventoryIsNotReachable() throws IOException {
        channel = channelTo(freePort());
        long start = System.nanoTime();

        assertThat(new InventoryChannelWarmUp(channel, token, Duration.ofMillis(500)).warmUp()).isFalse();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
        // enterIdle() runs on the channel's own executor, so the state follows a moment later.
        assertThat(stateWithin(Duration.ofSeconds(3), ConnectivityState.IDLE))
                .as("idle, not in reconnect backoff: the first checkout connects at once")
                .isEqualTo(ConnectivityState.IDLE);
    }

    private ConnectivityState stateWithin(Duration timeout, ConnectivityState expected) {
        long end = System.nanoTime() + timeout.toNanos();
        ConnectivityState state = channel.getState(false);
        while (state != expected && System.nanoTime() < end) {
            Thread.onSpinWait();
            state = channel.getState(false);
        }
        return state;
    }

    private int startServer() throws IOException {
        server = Grpc.newServerBuilderForPort(0, InsecureServerCredentials.create())
                .addService(new InventoryServiceGrpc.InventoryServiceImplBase() { })
                .build().start();
        return server.getPort();
    }

    private static ManagedChannel channelTo(int port) {
        return Grpc.newChannelBuilder("127.0.0.1:" + port, InsecureChannelCredentials.create()).build();
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
