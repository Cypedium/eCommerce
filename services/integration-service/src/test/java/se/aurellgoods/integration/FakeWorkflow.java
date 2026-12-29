package se.aurellgoods.integration;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** A carrier workflow (libs/contracts/openapi/carrier-workflow.v1.yaml) that records requests and answers as told. */
public final class FakeWorkflow {

    /** Closes the connection without an answer, after reading the request. */
    public static final int HANG_UP = -1;

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final HttpServer http;
    private volatile int status;
    private volatile String body;
    private volatile long delayMillis;

    public FakeWorkflow() {
        try {
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.createContext("/", this::handle);
        http.start();
        answers(200, "{\"trackingNumber\":\"PN1\"}");
    }

    /** Like a Logic App's trigger URL, with a signature that must arrive unchanged. */
    public URI url() {
        return URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/triggers/invoke?sv=1.0&sig=a%2Bb%2Fc");
    }

    public void answers(int status, String body) {
        answers(status, body, 0);
    }

    public void answers(int status, String body, long delayMillis) {
        this.status = status;
        this.body = body;
        this.delayMillis = delayMillis;
    }

    /** How many times the carrier was asked about this order. */
    public int calls(Object orderId) {
        return (int) requests.stream().filter(request -> request.contains(orderId.toString())).count();
    }

    public String lastRequest() {
        return requests.getLast();
    }

    public void stop() {
        http.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests.add(exchange.getRequestURI().getRawQuery() + " "
                + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (status == HANG_UP) {
            exchange.close();
            return;
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
