package org.panelweft.generation.candidate;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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

    @Test
    void bodyThatStopsAfterFirstByteTimesOutInsteadOfHanging() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CompletableFuture<Void> release = new CompletableFuture<>();
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/stalled.png", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write('x');
            exchange.getResponseBody().flush();
            started.countDown();
            release.join();
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            var fetcher = new JdkRemoteImageFetcher(client, Duration.ofMillis(500), 1024,
                    uri -> true);

            var future = fetcher.fetch(base + "/stalled.png", Media.PNG)
                    .toCompletableFuture();
            assertTrue(started.await(1, TimeUnit.SECONDS));
            long startedAt = System.nanoTime();
            var result = future.get(2, TimeUnit.SECONDS);
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.PROVIDER_UNAVAILABLE, result.problem().code());
            assertTrue(elapsedMillis < 1500, "elapsed=" + elapsedMillis);
        } finally {
            release.complete(null);
            server.stop(0);
        }
    }
}
