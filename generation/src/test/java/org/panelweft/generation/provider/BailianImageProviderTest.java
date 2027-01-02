package org.panelweft.generation.provider;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.panelweft.api.Code;
import org.panelweft.api.CredentialState;
import org.panelweft.api.CredentialStore;
import org.panelweft.api.Endpoint;
import org.panelweft.api.Media;
import org.panelweft.api.Mode;
import org.panelweft.api.Parameters;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.TaskId;
import org.panelweft.api.Unit;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.SendIntentRecord;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class BailianImageProviderTest {
    private static final String PROMPT = "雨夜站台，电影感";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void qwenRequestUsesDocumentedSyncShapeAndReturnsOnlyTheRemoteReference() throws Exception {
        var transport = new FakeTransport();
        transport.response = new BailianHttpResponse(200, """
                {"output":{"choices":[{"finish_reason":"stop","message":{"role":"assistant",
                "content":[{"image":"https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/q.png?Expires=1"}]}}]},
                "usage":{"output_image_count":1,"output_width":1024,"output_height":1024},
                "request_id":"req-qwen"}
                """);
        var provider = new BailianImageProvider(transport);

        var result = await(provider.submit(request("qwen-image-3.0-pro",
                "https://workspace.cn-beijing.maas.aliyuncs.com", 1024, 1024),
                guard(new FakeCredentials())));

        assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, result.remoteOutcome());
        assertEquals(SendIntentRecord.SendEvidence.PROVIDER_RESPONSE, result.sendEvidence());
        assertTrue(result.images().isEmpty());
        assertEquals(1, result.remoteImages().size());
        assertEquals(Media.PNG, result.remoteImages().getFirst().media());
        assertEquals("https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/q.png?Expires=1",
                result.remoteImages().getFirst().url());
        assertEquals("req-qwen", result.providerRequestId());
        assertEquals(200, result.httpStatus());
        assertEquals(1, result.reportedImageCount());
        assertEquals("BAILIAN", result.usageSource());
        assertNull(result.costAmount());

        assertEquals(1, transport.calls.get());
        assertEquals(URI.create("https://workspace.cn-beijing.maas.aliyuncs.com"
                + BailianImageProvider.ENDPOINT_PATH), transport.uri);
        assertEquals("test-api-key", transport.lastKey);
        JsonNode body = JSON.readTree(transport.lastBody);
        assertEquals("qwen-image-3.0-pro", body.path("model").asText());
        assertEquals(PROMPT, body.path("input").path("messages").get(0)
                .path("content").get(0).path("text").asText());
        JsonNode parameters = body.path("parameters");
        assertEquals(1, parameters.path("n").asInt());
        assertEquals("1024*1024", parameters.path("size").asText());
        assertFalse(parameters.path("prompt_extend").asBoolean());
        assertEquals("url", parameters.path("response_format").asText());
        assertTrue(parameters.path("thinking_mode").isMissingNode());
    }

    @Test
    void wanRequestUsesTheSharedEndpointWithWanOnlyParameters() throws Exception {
        var transport = new FakeTransport();
        transport.response = new BailianHttpResponse(200, wanSuccess(1));
        var provider = new BailianImageProvider(transport);

        var result = await(provider.submit(request("wan2.7-image",
                "https://workspace.cn-beijing.maas.aliyuncs.com/", 2048, 2048),
                guard(new FakeCredentials())));

        assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, result.remoteOutcome());
        assertEquals(1, result.remoteImages().size());
        JsonNode parameters = JSON.readTree(transport.lastBody).path("parameters");
        assertEquals(1, parameters.path("n").asInt());
        assertEquals("2048*2048", parameters.path("size").asText());
        assertFalse(parameters.path("thinking_mode").asBoolean());
        assertTrue(parameters.path("prompt_extend").isMissingNode());
        assertTrue(parameters.path("response_format").isMissingNode());
    }

    @Test
    void httpErrorsAreRecordedAsEvidenceAndServerErrorsStayUnknown() {
        var transport = new FakeTransport();
        transport.response = new BailianHttpResponse(401, """
                {"code":"InvalidApiKey","message":"No API-key provided.","request_id":"req-401"}
                """);
        var provider = new BailianImageProvider(transport);

        var unauthorized = await(provider.submit(request("wan2.7-image",
                "https://workspace.cn-beijing.maas.aliyuncs.com", 1024, 1024),
                guard(new FakeCredentials())));
        assertEquals(AttemptRecord.RemoteOutcome.FAILED, unauthorized.remoteOutcome());
        assertEquals(SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                unauthorized.sendEvidence());
        assertEquals("InvalidApiKey", unauthorized.errorCode());
        assertEquals("百炼鉴权失败", unauthorized.message());
        assertFalse(unauthorized.message().contains("No API-key"));

        transport.response = new BailianHttpResponse(503, """
                {"code":"ServiceUnavailable","message":"temporary","request_id":"req-503"}
                """);
        var unavailable = await(provider.submit(request("wan2.7-image",
                "https://workspace.cn-beijing.maas.aliyuncs.com", 1024, 1024),
                guard(new FakeCredentials())));
        assertEquals(AttemptRecord.RemoteOutcome.UNKNOWN, unavailable.remoteOutcome());
        assertEquals(503, unavailable.httpStatus());
        assertTrue(unavailable.remoteImages().isEmpty());
    }

    @Test
    void abnormalTwoHundredResponsesAreNotAcceptedAsSuccess() {
        var transport = new FakeTransport();
        var provider = new BailianImageProvider(transport);
        transport.response = new BailianHttpResponse(200, """
                {"output":{"choices":[{"message":{"content":[
                {"image":"https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/1.png"},
                {"image":"https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/2.png"}]}}]},
                "usage":{"image_count":2},"request_id":"req-two"}
                """);

        var tooMany = await(provider.submit(request("wan2.7-image",
                "https://workspace.cn-beijing.maas.aliyuncs.com", 1024, 1024),
                guard(new FakeCredentials())));
        assertEquals(AttemptRecord.RemoteOutcome.UNKNOWN, tooMany.remoteOutcome());
        assertEquals("RESPONSE_SHAPE", tooMany.errorCode());
        assertTrue(tooMany.remoteImages().isEmpty());

        transport.response = new BailianHttpResponse(200, "{}");
        var missing = await(provider.submit(request("wan2.7-image",
                "https://workspace.cn-beijing.maas.aliyuncs.com", 1024, 1024),
                guard(new FakeCredentials())));
        assertEquals(AttemptRecord.RemoteOutcome.UNKNOWN, missing.remoteOutcome());
        assertTrue(missing.remoteImages().isEmpty());
    }

    @Test
    void transportAndCredentialFailuresRespectTheMaybeAcceptedBoundary() {
        var transport = new FakeTransport();
        transport.failure = new IllegalStateException("controlled transport failure");
        var provider = new BailianImageProvider(transport);
        var call = assertThrows(CompletionException.class, () -> await(provider.submit(
                request("wan2.7-image", "https://workspace.cn-beijing.maas.aliyuncs.com",
                        1024, 1024), guard(new FakeCredentials()))));
        var transportFailure = assertInstanceOf(ProviderCallException.class, call.getCause());
        assertTrue(transportFailure.maybeAccepted());
        assertEquals(1, transport.calls.get());

        var absent = new FakeCredentials();
        absent.present = false;
        var credentialFailure = assertThrows(CompletionException.class, () -> await(
                provider.submit(request("wan2.7-image",
                        "https://workspace.cn-beijing.maas.aliyuncs.com", 1024, 1024),
                        guard(absent))));
        var cause = assertInstanceOf(ProviderCallException.class, credentialFailure.getCause());
        assertFalse(cause.maybeAccepted());
        assertEquals(1, transport.calls.get());
    }

    @Test
    void unsupportedModelAspectSizeAndHostAreRejectedBeforeTransport() {
        var transport = new FakeTransport();
        var provider = new BailianImageProvider(transport);
        var credentials = new FakeCredentials();

        assertLocalFailure(() -> provider.submit(request("unknown-model",
                "https://workspace.cn-beijing.maas.aliyuncs.com", 1024, 1024), guard(credentials)),
                "UNSUPPORTED_MODEL");
        assertLocalFailure(() -> provider.submit(request("wan2.7-image",
                "https://workspace.cn-beijing.maas.aliyuncs.com", 1024, 1024, "1:1"),
                guard(credentials)), "UNSUPPORTED_ASPECT");
        assertLocalFailure(() -> provider.submit(request("wan2.7-image",
                "https://workspace.cn-beijing.maas.aliyuncs.com", 100, 100), guard(credentials)),
                "UNSUPPORTED_SIZE");
        assertLocalFailure(() -> provider.submit(request("wan2.7-image",
                "https://provider.invalid", 1024, 1024), guard(credentials)), "ENDPOINT");
        assertEquals(0, transport.calls.get());
    }

    @Test
    void inferenceHostsMatchOnlyApprovedRegionsWorkspacesAndSharedHosts() {
        for (String host : List.of(
                "https://workspace.cn-beijing.maas.aliyuncs.com",
                "https://workspace.ap-southeast-1.maas.aliyuncs.com",
                "https://dashscope.aliyuncs.com",
                "https://dashscope-intl.aliyuncs.com")) {
            var transport = new FakeTransport();
            transport.response = new BailianHttpResponse(200, wanSuccess(1));
            var credentials = new FakeCredentials();
            var provider = new BailianImageProvider(transport);

            var result = await(provider.submit(request("wan2.7-image", host, 1024, 1024),
                    guard(credentials)));

            assertEquals(AttemptRecord.RemoteOutcome.SUCCEEDED, result.remoteOutcome(), host);
            assertEquals(1, transport.calls.get(), host);
            assertEquals(1, credentials.borrowCalls.get(), host);
        }
        for (String host : List.of(
                "https://workspace.cn-shanghai.maas.aliyuncs.com",
                "https://workspace.cn-beijing.ecs.aliyuncs.com",
                "https://workspace.cn-beijing.maas.aliyuncs.com.evil.invalid",
                "https://second.workspace.cn-beijing.maas.aliyuncs.com",
                "https://workspace.cn-beijing.maas.aliyuncs.com:8443",
                "https://workspace.cn-beijing.maas.aliyuncs.com/api/v1/services/other")) {
            var transport = new FakeTransport();
            var credentials = new FakeCredentials();
            var provider = new BailianImageProvider(transport);

            assertLocalFailure(() -> provider.submit(request("wan2.7-image", host, 1024, 1024),
                    guard(credentials)), "ENDPOINT");

            assertEquals(0, transport.calls.get(), host);
            assertEquals(0, credentials.borrowCalls.get(), host);
        }
    }

    @Test
    void modelProfilesAndRemoteReferenceDoNotPersistCredentials() {
        assertEquals(List.of("wan2.7-image", "wan2.7-image-pro", "qwen-image-3.0-pro"),
                BailianModels.modelNames());
        assertEquals("wan2.7-image", BailianModels.DEFAULT_MODEL);
        assertTrue(BailianModels.find("qwen-image-3.0-pro").orElseThrow().referenceImages()
                == org.panelweft.api.Support.YES);
        // Upstream protocol limits. PanelWeft still transmits text only.
        for (var model : BailianModels.modelNames()) {
            var profile = BailianModels.require(model);
            assertEquals(org.panelweft.api.Support.YES, profile.referenceImages());
            assertEquals(model.startsWith("wan") ? 9 : 3, profile.documentedReferenceImageLimit());
        }
        assertFalse(BailianModels.find("unknown-model").isPresent());
        assertThrows(IllegalArgumentException.class,
                () -> new RemoteImage("http://example.invalid/a.png", Media.PNG));
        var image = new RemoteImage("https://example.aliyuncs.com/a.png", Media.PNG);
        assertFalse(image.toString().contains("aliyuncs"));
    }

    private static ProviderRequest request(String model, String address, Integer width,
                                           Integer height) {
        return request(model, address, width, height, null);
    }

    private static ProviderRequest request(String model, String address, Integer width,
                                           Integer height, String aspect) {
        return new ProviderRequest(UUID.randomUUID(), new TaskId(UUID.randomUUID()), 1,
                new Endpoint(UUID.randomUUID(), Mode.REAL, address, model), PROMPT,
                new Parameters(1, width, height, aspect));
    }

    private static CredentialGuard guard(FakeCredentials credentials) {
        return new CredentialGuard(credentials, new EndpointCapabilityCache());
    }

    private static String wanSuccess(int count) {
        return "{\"output\":{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{"
                + "\"role\":\"assistant\",\"content\":[{\"image\":\"https://dashscope-result-bj."
                + "oss-cn-beijing.aliyuncs.com/w.png?Expires=1\",\"type\":\"image\"}]}}],"
                + "\"finished\":true},\"usage\":{\"image_count\":" + count
                + ",\"input_tokens\":10,\"output_tokens\":1,\"total_tokens\":11},"
                + "\"request_id\":\"req-wan\"}";
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private static void assertLocalFailure(org.junit.jupiter.api.function.Executable action,
                                           String errorCode) {
        var thrown = assertThrows(ProviderCallException.class, action::execute);
        assertFalse(thrown.maybeAccepted());
        assertEquals(errorCode, thrown.errorCode());
    }

    private static final class FakeTransport implements BailianTransport {
        final AtomicInteger calls = new AtomicInteger();
        volatile URI uri;
        volatile String lastKey;
        volatile String lastBody;
        volatile BailianHttpResponse response;
        volatile Throwable failure;

        @Override
        public CompletionStage<BailianHttpResponse> post(URI endpoint, char[] apiKey,
                                                        String jsonBody) {
            calls.incrementAndGet();
            uri = endpoint;
            lastKey = new String(apiKey);
            lastBody = jsonBody;
            if (failure != null) {
                return CompletableFuture.failedFuture(failure);
            }
            if (response == null) {
                return CompletableFuture.failedFuture(new IllegalStateException("no response"));
            }
            return CompletableFuture.completedFuture(response);
        }
    }

    private static final class FakeCredentials implements CredentialStore {
        volatile boolean present = true;
        volatile char[] lastBorrowed;
        final AtomicInteger borrowCalls = new AtomicInteger();

        @Override
        public CompletionStage<Result<CredentialState>> status(Endpoint service) {
            return CompletableFuture.completedFuture(new Result<>(Status.OK,
                    present ? CredentialState.PRESENT : CredentialState.ABSENT, null));
        }

        @Override
        public CompletionStage<Result<Unit>> set(Endpoint service, char[] secret) {
            present = true;
            return CompletableFuture.completedFuture(new Result<>(Status.OK, Unit.DONE, null));
        }

        @Override
        public CompletionStage<Result<Unit>> use(Endpoint service, Consumer<char[]> authorized) {
            borrowCalls.incrementAndGet();
            if (!present) {
                return CompletableFuture.completedFuture(ProviderResults.failed(
                        Code.CREDENTIAL_UNAVAILABLE, "missing credential"));
            }
            char[] secret = "test-api-key".toCharArray();
            lastBorrowed = secret;
            authorized.accept(secret);
            return CompletableFuture.completedFuture(new Result<>(Status.OK, Unit.DONE, null));
        }

        @Override
        public CompletionStage<Result<Unit>> remove(Endpoint service) {
            present = false;
            return CompletableFuture.completedFuture(new Result<>(Status.OK, Unit.DONE, null));
        }
    }
}
