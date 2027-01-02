package org.panelweft.generation.provider;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Real HTTP transport for the approved Bailian endpoint. It performs no retries. */
public final class JdkBailianTransport implements BailianTransport {
    // The synchronous result contains metadata and one image URL. Image bytes arrive separately.
    static final int MAX_RESPONSE_BYTES = 1_048_576;
    private final HttpClient client;
    private final Duration requestTimeout;
    private final boolean injected;

    public JdkBailianTransport() {
        this(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(), Duration.ofSeconds(600), false);
    }

    // Plain HTTP loopback is available only at the injected transport boundary.
    public JdkBailianTransport(HttpClient client, Duration requestTimeout) {
        this(client, requestTimeout, true);
    }

    private JdkBailianTransport(HttpClient client, Duration requestTimeout, boolean injected) {
        this.injected = injected;
        this.client = Objects.requireNonNull(client, "client");
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
        if (client.followRedirects() != HttpClient.Redirect.NEVER || client.authenticator().isPresent()
                || client.cookieHandler().isPresent()) {
            throw new IllegalArgumentException("Bailian transport must reject redirects and ambient credentials");
        }
        if (requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("invalid request timeout");
        }
    }

    @Override
    public CompletionStage<BailianHttpResponse> post(URI endpoint, char[] apiKey, String jsonBody) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(apiKey, "apiKey");
        Objects.requireNonNull(jsonBody, "jsonBody");
        boolean loopback = injected && "http".equals(endpoint.getScheme()) && "127.0.0.1".equals(endpoint.getHost());
        if (!loopback && !endpoint.toString().equals(BailianImageProvider.normalizeBaseUrl(endpoint.toString())
                + BailianImageProvider.ENDPOINT_PATH)) {
            throw new IllegalArgumentException("unapproved Bailian endpoint");
        }
        if (BailianTransport.tracingEnabled()) throw new IllegalStateException("HTTP tracing is enabled");
        // The caller clears this array after the callback returns; build the request now.
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + new String(apiKey))
                .POST(once(jsonBody))
                .build();
        return exchange(client, request, requestTimeout);
    }

    /** Never replay a paid request body, even when a client retries a stale connection. */
    static HttpRequest.BodyPublisher once(String json) {
        var consumed = new AtomicBoolean();
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        return HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofInputStream(
                () -> consumed.compareAndSet(false, true) ? new ByteArrayInputStream(bytes) : null),
                bytes.length);
    }

    static CompletionStage<BailianHttpResponse> exchange(HttpClient client, HttpRequest request,
                                                         Duration requestTimeout) {
        // JDK 21 stops the request timer at response headers. Keep the same deadline for the
        // body, including a peer which sends one byte and then never finishes the response.
        long started = System.nanoTime();
        long budget = TimeUnit.NANOSECONDS.convert(requestTimeout);
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .thenCompose(response -> read(response, budget - (System.nanoTime() - started)))
                .minimalCompletionStage();
    }

    private static CompletionStage<BailianHttpResponse> read(HttpResponse<InputStream> response, long remaining) {
        var stream = response.body();
        return CompletableFuture.supplyAsync(() -> {
            try (stream) {
                var bytes = stream.readNBytes(MAX_RESPONSE_BYTES + 1);
                if (bytes.length > MAX_RESPONSE_BYTES) throw new IOException("Bailian response too large");
                return new BailianHttpResponse(response.statusCode(), new String(bytes, StandardCharsets.UTF_8));
            } catch (IOException failure) {
                throw new CompletionException(failure);
            }
        }, Thread::startVirtualThread).orTimeout(remaining, TimeUnit.NANOSECONDS)
                .whenComplete((reply, failure) -> {
                    // A timed-out future alone does not interrupt the blocking read.
                    if (failure != null) {
                        try { stream.close(); } catch (IOException ignored) { /* retain original failure */ }
                    }
                });
    }
}
