package org.panelweft.generation.provider;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.panelweft.api.*;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(5)
class BailianModelProbeTest {
    private static final String MODEL = BailianModels.DEFAULT_MODEL;
    private static final String HOST = "workspace.cn-beijing.maas.aliyuncs.com";
    private static final String CATALOG = """
            {"success":true,"code":null,"output":{"models":[{"model":"wan2.7-image",
            "capabilities":["IG"],"inference_metadata":{"request_modality":["Text","Image"],
            "response_modality":["Image"]}}]}}""";

    @Test void probesTheExactModelWithOneGetAndNoProjectBody() {
        var keys = new Keys();
        var requests = new AtomicInteger();
        for (var model : BailianModels.modelNames()) {
            var probe = new BailianModelProbe(keys, request -> {
                requests.incrementAndGet();
                assertEquals("GET", request.method());
                assertTrue(request.bodyPublisher().isEmpty());
                assertEquals("https://" + HOST + "/api/v1/models?model=" + model
                        + "&capabilities=IG&page_size=1", request.uri().toString());
                assertTrue(request.headers().firstValue("Authorization").isPresent());
                assertEquals('\0', keys.borrowed[0]);
                return completedFuture(new BailianHttpResponse(200, CATALOG.replace(MODEL, model)));
            });
            var result = probe.probe(setting(HOST, model)).toCompletableFuture().join();
            assertEquals(Status.OK, result.status());
            assertEquals(BailianModels.require(model).capabilities(), result.value());
        }
        assertEquals(3, requests.get());
    }

    @Test void foreignHostsSharedDomainsAndUnapprovedModelsAreRejectedBeforeBorrowing() {
        var keys = new Keys();
        var probe = new BailianModelProbe(keys, request -> fail("transport was called"));
        for (var setting : List.of(setting("dashscope.aliyuncs.com", MODEL),
                setting("attacker.invalid", MODEL), setting(HOST + ".invalid", MODEL),
                setting(HOST, "unknown"), setting(HOST + "?token=secret", MODEL))) {
            assertEquals(Status.FAILED, probe.probe(setting).toCompletableFuture().join().status());
        }
        assertNull(keys.borrowed);
    }

    @Test void neverInfersModelCapabilityFromAuthenticationAloneOrEchoesAnErrorBody() {
        var keys = new Keys();
        for (var reply : List.of(new BailianHttpResponse(401, "private"),
                new BailianHttpResponse(302, "private"), new BailianHttpResponse(200, "private"),
                new BailianHttpResponse(200, CATALOG.replace("true", "false")),
                new BailianHttpResponse(200, CATALOG.replace("IG", "TG")),
                new BailianHttpResponse(200, CATALOG.replace("Image", "Audio")),
                new BailianHttpResponse(200, CATALOG.replace(MODEL, "wan2.7-image-pro")))) {
            var probe = new BailianModelProbe(keys, request -> completedFuture(reply));
            var result = probe.probe(setting(HOST, MODEL)).toCompletableFuture().join();
            assertEquals(Status.FAILED, result.status());
            assertFalse(result.problem().message().contains("private"));
        }
        var error = new BailianModelProbe(keys, request ->
                CompletableFuture.failedFuture(new IllegalArgumentException("private")));
        var result = error.probe(setting(HOST, MODEL)).toCompletableFuture().join();
        assertEquals(Status.FAILED, result.status());
        assertFalse(result.problem().message().contains("private"));
    }

    private static ServiceSetting setting(String host, String model) {
        return new ServiceSetting(new Endpoint(UUID.randomUUID(), Mode.REAL, "https://" + host, model), true, 1);
    }

    private static final class Keys implements CredentialStore {
        char[] borrowed;
        @Override public CompletionStage<Result<Unit>> use(Endpoint service, Consumer<char[]> authorized) {
            borrowed = new char[]{'x'};
            authorized.accept(borrowed);
            return completedFuture(new Result<>(Status.OK, Unit.DONE, null));
        }
        @Override public CompletionStage<Result<CredentialState>> status(Endpoint endpoint) { return fail(); }
        @Override public CompletionStage<Result<Unit>> set(Endpoint endpoint, char[] secret) { return fail(); }
        @Override public CompletionStage<Result<Unit>> remove(Endpoint endpoint) { return fail(); }
    }
}
