package org.panelweft.generation.provider;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletionStage;

/** Real HTTP transport for the approved Bailian endpoint. It performs no retries. */
public final class JdkBailianTransport implements BailianTransport {
    private final HttpClient client;
    private final Duration requestTimeout;

    public JdkBailianTransport() {
        this(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(), Duration.ofSeconds(180));
    }

    public JdkBailianTransport(HttpClient client, Duration requestTimeout) {
        this.client = Objects.requireNonNull(client, "client");
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
        if (client.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("Bailian transport must reject redirects");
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
        // The caller clears this array after the callback returns; build the request now.
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + new String(apiKey))
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        return client.sendAsync(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(response -> new BailianHttpResponse(response.statusCode(),
                        response.body()));
    }
}
