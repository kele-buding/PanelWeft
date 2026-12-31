package org.panelweft.generation.candidate;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.panelweft.api.Media;
import org.panelweft.api.Result;
import org.panelweft.generation.provider.RawImage;

/**
 * HTTPS downloader for provider-returned image references. The default policy accepts only
 * Alibaba Cloud HTTPS hosts, never follows redirects and never sends credentials. The bytes are
 * only checked for non-emptiness and size here; Core prepare performs actual image validation.
 */
public final class JdkRemoteImageFetcher implements RemoteImageFetcher {
    private final HttpClient client;
    private final Duration timeout;
    private final long maxBytes;
    private final Predicate<URI> allowed;

    public JdkRemoteImageFetcher() {
        this(HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build(),
                Duration.ofSeconds(120), ResponseStore.DEFAULT_MAX_BYTES,
                JdkRemoteImageFetcher::isTrustedBailianReference);
    }

    JdkRemoteImageFetcher(HttpClient client, Duration timeout, long maxBytes,
                          Predicate<URI> allowed) {
        this.client = Objects.requireNonNull(client, "client");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.allowed = Objects.requireNonNull(allowed, "allowed");
        if (timeout.isZero() || timeout.isNegative() || maxBytes <= 0) {
            throw new IllegalArgumentException("invalid downloader limits");
        }
        this.maxBytes = maxBytes;
    }

    @Override
    public CompletionStage<Result<RawImage>> fetch(String sourceUrl, Media media) {
        Objects.requireNonNull(sourceUrl, "sourceUrl");
        Objects.requireNonNull(media, "media");
        URI uri;
        try {
            uri = URI.create(sourceUrl);
        } catch (RuntimeException invalid) {
            return failed(org.panelweft.api.Code.PROVIDER_UNAVAILABLE, "图片下载地址无效");
        }
        if (!allowed.test(uri)) {
            return failed(org.panelweft.api.Code.PROVIDER_UNAVAILABLE, "图片下载地址不受信任");
        }
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(uri)
                    .timeout(timeout)
                    .GET()
                    .build();
        } catch (RuntimeException invalid) {
            return failed(org.panelweft.api.Code.PROVIDER_UNAVAILABLE, "图片下载地址无效");
        }
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .thenCompose(response -> {
                    InputStream body = response.body();
                    if (response.statusCode() != 200) {
                        closeQuietly(body);
                        return failed(org.panelweft.api.Code.PROVIDER_UNAVAILABLE, "图片下载失败");
                    }
                    CompletableFuture<Result<RawImage>> read = CompletableFuture.supplyAsync(
                            () -> readBody(body, media));
                    return read.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                            .whenComplete((ignored, failure) -> {
                                if (failure != null) {
                                    closeQuietly(body);
                                }
                            })
                            .exceptionally(failure -> CandidateResults.failed(
                                    org.panelweft.api.Code.PROVIDER_UNAVAILABLE,
                                    "图片下载超时或失败"));
                })
                .exceptionally(failure -> CandidateResults.failed(
                        org.panelweft.api.Code.PROVIDER_UNAVAILABLE, "图片下载失败"));
    }

    private Result<RawImage> readBody(InputStream body, Media media) {
        try (body) {
            int limit = maxBytes == Integer.MAX_VALUE ? Integer.MAX_VALUE
                    : (int) Math.min(maxBytes + 1, Integer.MAX_VALUE);
            byte[] bytes = body.readNBytes(limit);
            if (bytes.length == 0) {
                return CandidateResults.failed(
                        org.panelweft.api.Code.PROVIDER_UNAVAILABLE, "图片下载为空");
            }
            if (bytes.length > maxBytes) {
                return CandidateResults.failed(
                        org.panelweft.api.Code.INVALID_ARGUMENT, "生成图片超过保存上限");
            }
            return CandidateResults.ok(new RawImage(media, bytes));
        } catch (IOException failure) {
            return CandidateResults.failed(org.panelweft.api.Code.PROVIDER_UNAVAILABLE,
                    "图片下载失败");
        }
    }

    private static void closeQuietly(InputStream body) {
        try {
            body.close();
        } catch (IOException ignored) {
            // The request is already failing; closing is best effort.
        }
    }

    private static CompletionStage<Result<RawImage>> failed(org.panelweft.api.Code code,
                                                             String message) {
        return java.util.concurrent.CompletableFuture.completedFuture(
                CandidateResults.failed(code, message));
    }

    private static boolean isTrustedBailianReference(URI uri) {
        String host = uri.getHost();
        return "https".equalsIgnoreCase(uri.getScheme()) && host != null
                && uri.getUserInfo() == null
                && (uri.getPort() == -1 || uri.getPort() == 443)
                && (host.toLowerCase(Locale.ROOT).endsWith(".aliyuncs.com")
                || host.toLowerCase(Locale.ROOT).equals("aliyuncs.com"));
    }
}
