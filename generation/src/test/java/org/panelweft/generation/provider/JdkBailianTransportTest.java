package org.panelweft.generation.provider;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class JdkBailianTransportTest {
    @Test
    void postsJsonWithBearerHeaderToAnInjectedLocalServer() throws Exception {
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/generate", exchange -> {
            method.set(exchange.getRequestMethod());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            body.set(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            byte[] reply = "{\"request_id\":\"local\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, reply.length);
            exchange.getResponseBody().write(reply);
            exchange.close();
        });
        server.start();
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            var transport = new JdkBailianTransport(client, Duration.ofSeconds(5));
            String requestBody = "{\"model\":\"wan2.7-image\"}";
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/generate");

            var response = transport.post(uri, "test-key".toCharArray(), requestBody)
                    .toCompletableFuture().get();

            assertEquals(200, response.status());
            assertEquals("{\"request_id\":\"local\"}", response.body());
            assertEquals("POST", method.get());
            assertEquals("Bearer test-key", authorization.get());
            assertEquals("application/json", contentType.get());
            assertEquals(requestBody, body.get());
        } finally {
            server.stop(0);
        }
    }
}
