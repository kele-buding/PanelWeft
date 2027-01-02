package org.panelweft.app;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.panelweft.api.*;
import org.panelweft.generation.provider.*;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;

/** Only the OS keyring and the three network boundaries are substituted. No socket is opened. */
final class ControlledImages implements NativeCredentialStore.Vault {
    static final String ROOT = "https://panelweft-test.cn-beijing.maas.aliyuncs.com";
    private final Map<String, char[]> entries = new ConcurrentHashMap<>();
    private final String value = UUID.randomUUID().toString();
    final AtomicInteger posts = new AtomicInteger();
    final AtomicInteger gets = new AtomicInteger();
    final AtomicInteger probes = new AtomicInteger();
    final BlockingQueue<String> started = new LinkedBlockingQueue<>();
    volatile CompletableFuture<Void> inference = completedFuture(null);
    volatile CompletableFuture<Void> download = completedFuture(null);
    volatile CompletableFuture<Void> lookup = completedFuture(null);
    volatile boolean failDownload;
    volatile String expectedReceiver = ROOT;
    volatile String submitted;

    public char[] read(String account) {
        var existing = entries.get(account);
        return existing == null ? null : existing.clone();
    }
    public void put(String account, char[] secret) { entries.put(account, secret.clone()); }
    public void remove(String account) {
        var old = entries.remove(account);
        if (old != null) Arrays.fill(old, '\0');
    }

    String sampleSecret() { return value; }

    ImageServices services() {
        return new ImageServices(this::submit, credentials -> new BailianModelProbe(credentials, request -> {
            probes.incrementAndGet();
            if (!request.method().equals("GET") || request.bodyPublisher().isPresent()
                    || !request.uri().getPath().equals("/api/v1/models")
                    || !request.uri().getHost().equals(URI.create(ROOT).getHost())
                    || !request.headers().firstValue("Authorization").orElse("").equals("Bearer " + value)) {
                throw new AssertionError("Unexpected catalog request");
            }
            var model = BailianModels.modelNames().stream().filter(id ->
                    request.uri().getQuery().contains("model=" + id + "&")).findFirst().orElseThrow();
            return lookup.thenApply(ignored -> new BailianHttpResponse(200, """
                    {"success":true,"output":{"models":[{"model":"%s","capabilities":["IG"],
                    "inference_metadata":{"request_modality":["Text"],"response_modality":["Image"]}}]}}
                    """.formatted(model)));
        }), this::fetch, () -> this);
    }

    private CompletionStage<BailianHttpResponse> submit(URI uri, char[] borrowed, String body) {
        int n = posts.incrementAndGet();
        if (!Arrays.equals(value.toCharArray(), borrowed) || body.contains(value)
                || !uri.equals(URI.create(expectedReceiver + "/api/v1/services/aigc/multimodal-generation/generation"))) {
            throw new AssertionError("Unexpected receiver, credential or payload");
        }
        submitted = body;
        started.add("POST");
        return inference.thenApply(ignored -> new BailianHttpResponse(200, """
                {"request_id":"panelweft-%d","output":{"choices":[{"message":{"content":[
                {"image":"https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/p%d.png?Signature=fixture"}
                ]}}]},"usage":{"image_count":1}}
                """.formatted(n, n)));
    }

    private CompletionStage<Result<RawImage>> fetch(String address, Media media) {
        gets.incrementAndGet();
        if (!address.endsWith("?Signature=fixture") || address.contains(value)) throw new AssertionError();
        started.add("GET");
        return download.thenApply(ignored -> {
            if (failDownload) return fail(Code.PROVIDER_UNAVAILABLE);
            try {
                var out = new ByteArrayOutputStream();
                ImageIO.write(DemoProject.draw(address.contains("/p1.png") ? 4 : 2), "png", out);
                return ok(new RawImage(Media.PNG, out.toByteArray()));
            } catch (java.io.IOException ex) {
                throw new CompletionException(ex);
            }
        });
    }
}
