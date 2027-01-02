package org.panelweft.generation.candidate;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.panelweft.api.Code;
import org.panelweft.api.Media;
import org.panelweft.api.Result;
import org.panelweft.generation.provider.BailianImages;
import org.panelweft.generation.provider.BailianTransport;
import org.panelweft.generation.provider.RawImage;

/**
 * HTTPS downloader for provider-returned image references. The default policy accepts only
 * DashScope result buckets, never follows redirects and never sends credentials. Transport
 * checks precede Core prepare, which validates the complete image and its decoding budget.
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
                BailianImages::trusted);
    }

    JdkRemoteImageFetcher(HttpClient client, Duration timeout, long maxBytes,
                          Predicate<URI> allowed) {
        this.client = Objects.requireNonNull(client, "client");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.allowed = Objects.requireNonNull(allowed, "allowed");
        if (client.followRedirects() != HttpClient.Redirect.NEVER
                || client.authenticator().isPresent() || client.cookieHandler().isPresent()) {
            throw new IllegalArgumentException("unsafe result client");
        }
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
            return failed(Code.PROVIDER_UNAVAILABLE, "图片下载地址无效");
        }
        if (BailianTransport.tracingEnabled()) {
            return failed(Code.PROVIDER_UNAVAILABLE, "请关闭 HTTP 调试输出后再下载");
        }
        if (!allowed.test(uri)) {
            return failed(Code.PROVIDER_UNAVAILABLE, "图片下载地址不受信任");
        }
        if (expired(uri)) return failed(Code.FORBIDDEN, "图片地址已过期，不会重新生成");
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(uri)
                    .timeout(timeout)
                    .GET()
                    .build();
        } catch (RuntimeException invalid) {
            return failed(Code.PROVIDER_UNAVAILABLE, "图片下载地址无效");
        }
        long started = System.nanoTime();
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .thenCompose(response -> {
                    InputStream body = response.body();
                    if (response.statusCode() != 200) {
                        closeQuietly(body);
                        return switch (response.statusCode()) {
                            case 403, 410 -> failed(Code.FORBIDDEN, "图片地址已过期或访问被拒，不会重新生成");
                            default -> failed(Code.PROVIDER_UNAVAILABLE, "图片下载失败");
                        };
                    }
                    String type = response.headers().firstValue("Content-Type").orElse("application/octet-stream")
                            .split(";", 2)[0].strip().toLowerCase(java.util.Locale.ROOT);
                    if (!type.startsWith("image/") && !type.equals("application/octet-stream")
                            && !type.equals("binary/octet-stream")) {
                        closeQuietly(body);
                        return failed(Code.RESOURCE_UNREADABLE, "下载内容不是图片");
                    }
                    boolean png = type.equals("image/png")
                            || media == Media.PNG && "https".equalsIgnoreCase(uri.getScheme());
                    CompletableFuture<Result<RawImage>> read = CompletableFuture.supplyAsync(
                            () -> readBody(body, media, png), Thread::startVirtualThread);
                    long remaining = TimeUnit.NANOSECONDS.convert(timeout) - (System.nanoTime() - started);
                    return read.orTimeout(remaining, TimeUnit.NANOSECONDS)
                            .whenComplete((ignored, failure) -> {
                                if (failure != null) {
                                    closeQuietly(body);
                                }
                            })
                            .exceptionally(failure -> CandidateResults.failed(
                                    Code.PROVIDER_UNAVAILABLE,
                                    "图片下载超时或失败"));
                })
                .exceptionally(failure -> CandidateResults.failed(
                        Code.PROVIDER_UNAVAILABLE, "图片下载失败"));
    }

    private Result<RawImage> readBody(InputStream body, Media media, boolean png) {
        try (body) {
            int limit = maxBytes == Integer.MAX_VALUE ? Integer.MAX_VALUE
                    : (int) Math.min(maxBytes + 1, Integer.MAX_VALUE);
            byte[] bytes = body.readNBytes(limit);
            if (bytes.length == 0) {
                return CandidateResults.failed(
                        Code.PROVIDER_UNAVAILABLE, "图片下载为空");
            }
            if (bytes.length > maxBytes) {
                return CandidateResults.failed(
                        Code.INVALID_ARGUMENT, "生成图片超过保存上限");
            }
            // Check the transport envelope before persisting any remotely supplied bytes.
            // Core still verifies every chunk CRC, dimensions, decode budget and actual pixels.
            if (png && !pngEnvelope(bytes)) {
                return CandidateResults.failed(Code.RESOURCE_UNREADABLE, "下载图片格式不正确或数据不完整");
            }
            return CandidateResults.ok(new RawImage(media, bytes));
        } catch (IOException failure) {
            return CandidateResults.failed(Code.PROVIDER_UNAVAILABLE,
                    "图片下载失败");
        }
    }

    private static boolean pngEnvelope(byte[] bytes) {
        var view = ByteBuffer.wrap(bytes);
        return bytes.length >= 45 && view.getLong(0) == 0x89504E470D0A1A0AL
                && view.getLong(bytes.length - 12) == 0x0000000049454E44L
                && view.getInt(bytes.length - 4) == 0xAE426082;
    }

    private static void closeQuietly(InputStream body) {
        try {
            body.close();
        } catch (IOException ignored) {
            // The request is already failing; closing is best effort.
        }
    }

    private static CompletionStage<Result<RawImage>> failed(Code code, String message) {
        return java.util.concurrent.CompletableFuture.completedFuture(
                CandidateResults.failed(code, message));
    }

    /** OSS version 1 signs a Unix timestamp. Other signature versions are left to the server. */
    private static boolean expired(URI uri) {
        String query = uri.getRawQuery();
        if (query == null) return false;
        for (String pair : query.split("&")) {
            if (pair.startsWith("Expires=")) {
                try {
                    return Long.parseLong(pair.substring(8)) <= Instant.now().getEpochSecond();
                } catch (NumberFormatException invalid) {
                    return false;
                }
            }
        }
        return false;
    }
}
