package org.panelweft.generation.provider;

import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.generation.store.AttemptRecord.RemoteOutcome;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class BailianProtocolTest {
    private static final String ROOT = "https://demo-2.cn-beijing.maas.aliyuncs.com";
    private static final String SHARED = "https://dashscope-intl.aliyuncs.com";
    private static final String IMAGE = "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/task-xxx.png";
    private static final String JSON = """
            {"output":{"choices":[{"message":{"content":[{"image":"%s"}]}}],"finished":true},
            "usage":{"image_count":1}}
            """.formatted(IMAGE);
    private static final String MARKER = "private-probe-data";
    private final EndpointCapabilityCache cache = new EndpointCapabilityCache();
    private final Keys keys = new Keys();
    private final CredentialGuard guard = new CredentialGuard(keys, cache);

    @Test void canonicalRecipientAndUrlNeverDoubleAppendTheOperation() {
        for (String suffix : List.of("/", "/api/v1", "/api/v1/", BailianImageProvider.ENDPOINT_PATH + "/")) {
            String pasted = "  HTTPS://DEMO-2.CN-BEIJING.maas.aliyuncs.com:443" + suffix + "   ";
            assertEquals(ROOT, BailianImageProvider.normalizeBaseUrl(pasted));
            var adapter = new BailianImageProvider((url, key, body) -> {
                assertEquals(URI.create(ROOT + BailianImageProvider.ENDPOINT_PATH), url);
                return completedFuture(new BailianHttpResponse(200, JSON));
            });
            assertEquals(RemoteOutcome.SUCCEEDED, adapter.submit(request(pasted), guard)
                    .toCompletableFuture().join().remoteOutcome());
        }
    }

    @Test void encodedPathsAndDeceptiveRecipientsFailWithoutCredentialsOrEcho() {
        for (String invalid : List.of(ROOT + "/api/v1/api/v1", ROOT + "/%61pi/v1",
                ROOT + ":", ROOT + ":0443", ROOT + "?key=" + MARKER, ROOT + "#" + MARKER,
                "http://dashscope.aliyuncs.com", "https://127.0.0.1", "https://[::1]",
                "https://" + MARKER + "@dashscope.aliyuncs.com", "https://dashscope.aliyuncs.com.evil.invalid",
                "https://[invalid " + MARKER, "https://sk-test.cn-beijing.maas.aliyuncs.com")) {
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> BailianImageProvider.normalizeBaseUrl(invalid));
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains(MARKER));
            var adapter = new BailianImageProvider((url, key, body) -> fail("must not send"));
            var rejected = assertThrows(ProviderCallException.class, () -> adapter.submit(request(invalid), guard));
            assertFalse(rejected.maybeAccepted());
        }
        assertEquals(0, keys.count);
    }

    @ParameterizedTest
    @ValueSource(strings = {"wan2.7-image", "wan2.7-image-pro", "qwen-image-3.0-pro"})
    void synchronousSingleTextRequestUsesTheSelectedProfile(String model) throws Exception {
        var profile = BailianModels.require(model);
        int width = profile.supportsPromptExtend() ? 512 : model.endsWith("-pro") ? 4096 : 2048;
        assertFalse(BailianModels.displayName(model).isBlank());
        var captured = new CompletableFuture<String>();
        var adapter = new BailianImageProvider((url, key, body) -> {
            captured.complete(body);
            return completedFuture(new BailianHttpResponse(200, JSON));
        });
        var original = request(ROOT);
        var selected = new ProviderRequest(original.intentId(), original.taskId(), 1,
                new Endpoint(UUID.randomUUID(), Mode.REAL, ROOT, model), "月光下的邮局",
                new Parameters(1, width, width, null));
        var value = adapter.submit(selected, guard).toCompletableFuture().join();
        assertEquals(RemoteOutcome.SUCCEEDED, value.remoteOutcome());
        var body = new ObjectMapper().readTree(captured.join());
        assertEquals(model, body.path("model").asText());
        assertEquals(1, body.at("/input/messages").size());
        assertEquals("user", body.at("/input/messages/0/role").asText());
        var content = body.at("/input/messages/0/content");
        assertEquals(1, content.size());
        assertEquals(1, content.get(0).size());
        assertEquals(selected.prompt(), content.at("/0/text").asText());
        assertEquals(1, body.at("/parameters/n").asInt());
        assertEquals(width + "*" + width, body.at("/parameters/size").asText());
        assertEquals(profile.supportsThinkingMode(), body.path("parameters").has("thinking_mode"));
        assertEquals(profile.supportsPromptExtend(), body.path("parameters").has("prompt_extend"));
        assertEquals(profile.acceptsResponseFormat(), body.path("parameters").has("response_format"));
        assertEquals(1, keys.count);
    }

    @Test void invalidSettingsAndWanTruncationAreRejectedBeforeTransport() {
        var wan = BailianModels.require(BailianModels.DEFAULT_MODEL);
        for (var bad : List.of(new Parameters(2, 1024, 1024, null),
                new Parameters(1, 8192, 128, null), new Parameters(1, 512, 512, null),
                new Parameters(1, 4096, 4096, null))) {
            assertThrows(ProviderCallException.class, () -> BailianImageProvider.validateOutput(wan, bad));
        }
        var p = request(ROOT);
        String prompt = "云".repeat(4999) + Character.toString(0x20000);
        BailianImageProvider.validatePrompt(wan, prompt);
        var longer = new ProviderRequest(p.intentId(), p.taskId(), 1, p.endpoint(), prompt + "。", p.parameters());
        var adapter = new BailianImageProvider((uri, key, body) -> fail("must not send"));
        var invalid = assertThrows(ProviderCallException.class, () -> adapter.submit(longer, guard));
        assertEquals("PROMPT_TOO_LONG", invalid.errorCode());
        assertEquals(0, keys.count);
    }

    @Test void sharedRootRequiresLocalCredentialButCannotClaimRemoteSuccess() {
        var endpoint = new ServiceSetting(request(SHARED).endpoint(), true, 1);
        var service = new ConnectionService(cache, guard,
                new BailianModelProbe(keys, get -> fail("no content-free catalog")), Clock.systemUTC());
        assertEquals(Status.FAILED, service.readyForDispatch(endpoint).toCompletableFuture().join().status());
        keys.present = false;
        assertEquals(Status.FAILED, service.probe(endpoint).toCompletableFuture().join().status());
        keys.present = true;
        var proof = service.probe(endpoint).toCompletableFuture().join();
        assertEquals(Status.OK, proof.status());
        assertFalse(proof.value().catalogVerified());
        assertSame(proof.value(), service.readyForDispatch(endpoint).toCompletableFuture().join().value());
        assertEquals(0, keys.count);
        assertEquals(Status.FAILED, service.readyForDispatch(new ServiceSetting(endpoint.endpoint(), true, 2))
                .toCompletableFuture().join().status());
    }

    @Test void onlyExplicitlyUnsupportedCatalogCanUseDocumentedCapabilities() {
        var endpoint = new ServiceSetting(request(ROOT).endpoint(), true, 1);
        for (int status : List.of(404, 405)) {
            var service = connections(status, "{\"code\":\"MethodNotAllowed\"}");
            var reply = service.probe(endpoint).toCompletableFuture().join();
            assertEquals(Status.OK, reply.status());
            assertFalse(reply.value().catalogVerified());
            assertSame(reply.value(), service.readyForDispatch(endpoint).toCompletableFuture().join().value());
        }
        for (int status : List.of(200, 302, 401, 403, 404, 405, 429, 500)) {
            var service = connections(status, "{\"code\":\"AccessDenied\",\"message\":\"" + MARKER + "\"}");
            var reply = service.probe(endpoint).toCompletableFuture().join();
            assertEquals(Status.FAILED, reply.status());
            assertTrue(BailianModelProbe.knownMessage(reply.problem().message()));
            assertFalse(reply.problem().message().contains(MARKER));
            if (status == 401) assertEquals(Code.CREDENTIAL_UNAVAILABLE, reply.problem().code());
            if (status == 403) assertEquals(Code.FORBIDDEN, reply.problem().code());
            assertTrue(service.cached(endpoint).isEmpty());
        }
        var network = new BailianModelProbe(keys, get -> CompletableFuture.failedFuture(
                new javax.net.ssl.SSLHandshakeException(MARKER)));
        var failed = new ConnectionService(cache, guard, network, Clock.systemUTC())
                .probe(endpoint).toCompletableFuture().join();
        assertEquals(Status.FAILED, failed.status());
        assertFalse(failed.problem().message().contains(MARKER));
        assertTrue(cache.find(endpoint).isEmpty());
    }

    @Test void anUntrustedRedirectOrInconsistentPayloadCannotYieldADownload() {
        for (String malformed : List.of(JSON + "{}", JSON + "trailing",
                JSON.replace("true", "false"), JSON.replace("count\":1", "count\":2"),
                JSON.replace(IMAGE, "https://example.invalid/xyz.png"),
                JSON.replace(IMAGE, "https://other.oss-cn-beijing.aliyuncs.com/xyz.png"),
                JSON.replace(IMAGE, IMAGE + "#fragment"),
                JSON.replace(IMAGE, IMAGE + "?key=sk-test-credential"))) {
            var adapter = new BailianImageProvider((url, key, body) ->
                    completedFuture(new BailianHttpResponse(200, malformed)));
            var reply = adapter.submit(request(ROOT), guard).toCompletableFuture().join();
            assertEquals(RemoteOutcome.UNKNOWN, reply.remoteOutcome());
            assertTrue(reply.remoteImages().isEmpty());
        }
    }

    @Test void providerFailureCategoriesDoNotReplayOrLeakRawErrors() {
        assertTrue(reject(429, "Throttling.RateQuota").message().contains("限流"));
        assertTrue(reject(429, "Throttling.AllocationQuota").message().contains("额度"));
        assertTrue(reject(403, "Arrearage").message().contains("账户"));
        assertTrue(reject(403, "AccessDenied").message().contains("无权"));
        assertTrue(reject(404, "ModelNotFound").message().contains("模型"));
        for (int status : List.of(302, 408, 499, 500, 503, 504)) {
            assertEquals(RemoteOutcome.UNKNOWN, reject(status, "Timeout").remoteOutcome());
        }
    }

    @Test void defaultTransportAlsoChecksTheFinalRecipientBeforeCreatingTheRequest() {
        var transport = new JdkBailianTransport();
        for (String url : List.of("http://127.0.0.1", "https://example.invalid", ROOT, ROOT + "/api/v1/models")) {
            assertThrows(IllegalArgumentException.class, () -> transport.post(URI.create(url), new char[]{'x'}, "{}"));
        }
    }

    @Test void jdkCannotResubscribeAndSendTheSameJsonAgain() {
        var once = JdkBailianTransport.once("单图");
        var first = HttpResponse.BodySubscribers.ofString(java.nio.charset.StandardCharsets.UTF_8);
        var second = HttpResponse.BodySubscribers.ofString(java.nio.charset.StandardCharsets.UTF_8);
        once.subscribe(collector(first));
        assertEquals("单图", first.getBody().toCompletableFuture().join());
        once.subscribe(collector(second));
        assertThrows(java.util.concurrent.CompletionException.class,
                () -> second.getBody().toCompletableFuture().join());
    }

    private static java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer> collector(
            HttpResponse.BodySubscriber<String> target) {
        return new java.util.concurrent.Flow.Subscriber<>() {
            @Override public void onSubscribe(java.util.concurrent.Flow.Subscription s) { target.onSubscribe(s); }
            @Override public void onNext(java.nio.ByteBuffer data) { target.onNext(List.of(data)); }
            @Override public void onError(Throwable failure) { target.onError(failure); }
            @Override public void onComplete() { target.onComplete(); }
        };
    }

    private ProviderResult reject(int status, String code) {
        var calls = new AtomicInteger();
        var adapter = new BailianImageProvider((url, key, body) -> {
            calls.incrementAndGet();
            return completedFuture(new BailianHttpResponse(status,
                    "{\"code\":\"" + code + "\",\"message\":\"" + MARKER + "\"}"));
        });
        var reply = adapter.submit(request(ROOT), guard).toCompletableFuture().join();
        assertEquals(1, calls.get());
        assertFalse(reply.message().contains(MARKER));
        return reply;
    }

    private ConnectionService connections(int status, String body) {
        return new ConnectionService(cache, guard, new BailianModelProbe(keys,
                get -> completedFuture(new BailianHttpResponse(status, body))), Clock.systemUTC());
    }

    private static ProviderRequest request(String address) {
        return new ProviderRequest(UUID.randomUUID(), new TaskId(UUID.randomUUID()), 1,
                new Endpoint(UUID.randomUUID(), Mode.REAL, address, BailianModels.DEFAULT_MODEL),
                "未公开的创作内容", new Parameters(1, 1024, 1024, null));
    }

    private static final class Keys implements CredentialStore {
        boolean present = true;
        int count;
        @Override public CompletionStage<Result<CredentialState>> status(Endpoint service) {
            return completedFuture(new Result<>(Status.OK,
                    present ? CredentialState.PRESENT : CredentialState.ABSENT, null));
        }
        @Override public CompletionStage<Result<Unit>> use(Endpoint service, Consumer<char[]> authorized) {
            count++;
            char[] borrowed = {'x'};
            authorized.accept(borrowed);
            assertEquals('\0', borrowed[0]);
            return completedFuture(new Result<>(Status.OK, Unit.DONE, null));
        }
        @Override public CompletionStage<Result<Unit>> set(Endpoint endpoint, char[] secret) { return fail(); }
        @Override public CompletionStage<Result<Unit>> remove(Endpoint endpoint) { return fail(); }
    }
}
