package org.panelweft.generation.provider;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.panelweft.api.Code;
import org.panelweft.api.CredentialStore;
import org.panelweft.api.Endpoint;
import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;
import org.panelweft.api.Status;

import static java.util.concurrent.CompletableFuture.completedFuture;

/**
 * Content-free authenticated GET. The catalog verifies visibility, not inference entitlement.
 * See https://help.aliyun.com/zh/model-studio/list-models .
 */
public final class BailianModelProbe implements ProviderProbe {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private final CredentialGuard credentials;
    private final Function<HttpRequest, CompletionStage<BailianHttpResponse>> transport;

    private enum Issue {
        UNAVAILABLE("该地址暂不支持模型查询，真实生成尚未验证"),
        INVALID("请选择已启用的百炼模型及有效服务地址"),
        NO_KEY("无法取得百炼凭据，请核对当前设置"),
        NETWORK("模型清单查询失败，请检查网络、证书及服务状态"),
        INVALID_KEY("凭据无效，请核对密钥与地域"),
        FORBIDDEN("无权查询所选模型，请核对服务及模型授权"),
        RATE_LIMIT("模型查询受限，请稍后再试"),
        TOO_LARGE("模型清单超过大小限制"),
        SERVER("模型清单服务不可用"),
        UNKNOWN_ROUTE("服务地址或模型不可用"),
        INVALID_REPLY("模型清单格式无效"),
        NOT_LISTED("模型不可用或未核实所选模型的文生图能力"),
        DEBUG("请关闭 HTTP 调试输出后再测试连接");

        final String message;
        Issue(String message) { this.message = message; }
    }

    public static boolean knownMessage(String message) {
        for (var issue : Issue.values()) if (issue.message.equals(message)) return true;
        return false;
    }

    public BailianModelProbe(CredentialStore credentials) {
        this(credentials, request -> JdkBailianTransport.exchange(Client.HTTP, request, TIMEOUT));
    }

    public BailianModelProbe(CredentialStore credentials,
                             Function<HttpRequest, CompletionStage<BailianHttpResponse>> transport) {
        this.credentials = new CredentialGuard(credentials, new EndpointCapabilityCache());
        this.transport = Objects.requireNonNull(transport);
    }

    /** The catalog contract lists workspace URLs only for the two supported regions. */
    public static boolean catalogUnavailable(Endpoint endpoint) {
        return BailianImageProvider.supports(endpoint) && BailianImageProvider.sharedHost(endpoint.address());
    }

    /** A direct catalog query must not report success if no catalog was verified. */
    @Override public CompletionStage<Result<ProviderCapabilities>> probe(ServiceSetting setting) {
        return report(setting, Clock.systemUTC()).thenApply(reply -> {
            if (reply.status() != Status.OK) return new Result<>(reply.status(), null, reply.problem());
            if (!reply.value().catalogVerified()) {
                return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, Issue.UNAVAILABLE.message);
            }
            return new Result<>(Status.OK, reply.value().capabilities(), null);
        });
    }

    @Override public CompletionStage<Result<ProbeView>> report(ServiceSetting setting, Clock clock) {
        var endpoint = setting.endpoint();
        if (!setting.enabled() || !BailianImageProvider.supports(endpoint)) {
            return failed(Code.PROVIDER_UNAVAILABLE, Issue.INVALID.message);
        }
        if (BailianTransport.tracingEnabled()) return failed(Code.PROVIDER_UNAVAILABLE, Issue.DEBUG.message);
        if (catalogUnavailable(endpoint)) return completedFuture(observation(setting, clock, false));
        URI uri = URI.create(BailianImageProvider.normalizeBaseUrl(endpoint.address()) +
                "/api/v1/models?model=" + endpoint.model() + "&capabilities=IG&page_size=1");
        var request = new AtomicReference<HttpRequest>();
        return completedFuture(setting).thenCompose(service -> credentials.use(service, key -> {
            if (key != null && key.length > 0) {
                request.compareAndSet(null, HttpRequest.newBuilder(uri).GET().timeout(TIMEOUT)
                        .header("Authorization", "Bearer " + new String(key)).build());
            }
        })).thenCompose(grant -> {
            var get = request.getAndSet(null);
            if (grant.status() != Status.OK || get == null) {
                return failed(Code.CREDENTIAL_UNAVAILABLE, Issue.NO_KEY.message);
            }
            return transport.apply(get).thenApply(reply -> verify(setting, clock, reply));
        }).exceptionally(failure -> ProviderResults.failed(Code.PROVIDER_UNAVAILABLE,
                Issue.NETWORK.message));
    }

    private static Result<ProbeView> observation(ServiceSetting setting, Clock clock, boolean verified) {
        var capabilities = BailianModels.require(setting.endpoint().model()).capabilities();
        return new Result<>(Status.OK, new ProbeView(setting, clock.instant(), capabilities, verified), null);
    }

    private static Result<ProbeView> verify(ServiceSetting setting, Clock clock, BailianHttpResponse reply) {
        int status = reply.status();
        if (status == 401) return ProviderResults.failed(Code.CREDENTIAL_UNAVAILABLE, Issue.INVALID_KEY.message);
        if (status == 403) return ProviderResults.failed(Code.FORBIDDEN, Issue.FORBIDDEN.message);
        if (status == 429) return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, Issue.RATE_LIMIT.message);
        if (reply.body().length() > JdkBailianTransport.MAX_RESPONSE_BYTES) {
            return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, Issue.TOO_LARGE.message);
        }
        if (status != 200 && status != 404 && status != 405) {
            return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, Issue.SERVER.message);
        }
        try {
            var root = JSON.readTree(reply.body());
            // Only an explicit route/method rejection can stand in for an absent catalog.
            // In particular, never convert an ordinary 404, a model error or HTML into support.
            if (status == 404 || status == 405) {
                String error = root.path("code").asText("");
                if (error.equals("ApiNotFound") || error.equals("UnsupportedApi")
                        || error.equals("MethodNotAllowed") || error.equals("UnsupportedOperation")) {
                    return observation(setting, clock, false);
                }
                return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, Issue.UNKNOWN_ROUTE.message);
            }
            var models = root.path("output").path("models");
            if (root.path("success").isBoolean() && root.path("success").booleanValue()
                    && !root.hasNonNull("code") && models.isArray() && models.size() == 1) {
                var entry = models.get(0);
                var metadata = entry.path("inference_metadata");
                if (setting.endpoint().model().equals(entry.path("model").textValue())
                        && contains(entry.path("capabilities"), "IG")
                        && contains(metadata.path("request_modality"), "Text")
                        && contains(metadata.path("response_modality"), "Image")) {
                    return observation(setting, clock, true);
                }
            }
        } catch (IOException invalid) {
            return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, Issue.INVALID_REPLY.message);
        }
        return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, Issue.NOT_LISTED.message);
    }

    private static boolean contains(JsonNode array, String exact) {
        if (array.isArray()) for (var value : array) if (exact.equals(value.textValue())) return true;
        return false;
    }

    private static CompletionStage<Result<ProbeView>> failed(Code code, String message) {
        return completedFuture(ProviderResults.failed(code, message));
    }

    private static final class Client {
        private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10)).build();
    }
}
