package org.panelweft.generation.provider;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class BailianResponseLimitTest {
    @Test
    void stalledBodyAfterHeadersIsClosedAndNeverRetried() throws Exception {
        assertInstanceOf(TimeoutException.class, incompleteResponse(new byte[]{'{'}, Duration.ofSeconds(2)));
    }

    @Test
    void oversizedChunkedJsonIsRejectedWithoutWaitingForEndOfStream() throws Exception {
        assertInstanceOf(IOException.class, incompleteResponse(
                new byte[JdkBailianTransport.MAX_RESPONSE_BYTES + 1], Duration.ofSeconds(12)));
    }

    /** The server deliberately does not finish its response until the client has released it. */
    private static Throwable incompleteResponse(byte[] chunk, Duration deadline) throws Exception {
        var flushed = new CountDownLatch(1);
        var release = new CompletableFuture<Void>();
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/generate", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200, 0);
                var output = exchange.getResponseBody();
                output.write(chunk);
                output.flush();
                flushed.countDown();
                release.join();
            }
        });
        server.start();
        var client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        try {
            var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/generate");
            var post = new JdkBailianTransport(client, deadline)
                    .post(uri, "test-key".toCharArray(), "{}").toCompletableFuture();
            assertTrue(flushed.await(4, TimeUnit.SECONDS));
            var failure = assertThrows(ExecutionException.class, () -> post.get(6, TimeUnit.SECONDS));
            client.shutdown();
            assertTrue(client.awaitTermination(Duration.ofSeconds(3)), "Response body still open");
            assertEquals(1, calls.get());
            return failure.getCause();
        } finally {
            release.complete(null);
            server.stop(0);
            client.shutdownNow();
        }
    }
}
