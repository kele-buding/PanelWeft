package org.panelweft.generation.candidate;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.panelweft.api.Code;
import org.panelweft.api.Media;
import org.panelweft.api.Status;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class JdkRemoteImageFetcherTest {
    @Test
    void defaultPolicyRejectsNonBailianHostBeforeAnyRequest() {
        var result = new JdkRemoteImageFetcher()
                .fetch("http://127.0.0.1/image.png", Media.PNG)
                .toCompletableFuture().join();
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.PROVIDER_UNAVAILABLE, result.problem().code());
    }

    @Test
    void getsBytesFromInjectedLocalServerAndEnforcesTheLimit() throws Exception {
        byte[] image = "not-decoded-by-B".getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/image.png", exchange -> {
            exchange.sendResponseHeaders(200, image.length);
            exchange.getResponseBody().write(image);
            exchange.close();
        });
        server.createContext("/missing.png", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            var fetcher = new JdkRemoteImageFetcher(client, Duration.ofSeconds(5), 1024,
                    uri -> true);

            var downloaded = fetcher.fetch(base + "/image.png", Media.PNG)
                    .toCompletableFuture().join();

            assertEquals(Status.OK, downloaded.status());
            assertArrayEquals(image, downloaded.value().bytes());
            assertEquals(Media.PNG, downloaded.value().media());

            var missing = fetcher.fetch(base + "/missing.png", Media.PNG)
                    .toCompletableFuture().join();
            assertEquals(Status.FAILED, missing.status());
            assertEquals(Code.PROVIDER_UNAVAILABLE, missing.problem().code());

            var tooLarge = new JdkRemoteImageFetcher(client, Duration.ofSeconds(5), 4,
                    uri -> true).fetch(base + "/image.png", Media.PNG)
                    .toCompletableFuture().join();
            assertEquals(Status.FAILED, tooLarge.status());
            assertEquals(Code.INVALID_ARGUMENT, tooLarge.problem().code());
        } finally {
            server.stop(0);
        }
    }
}
