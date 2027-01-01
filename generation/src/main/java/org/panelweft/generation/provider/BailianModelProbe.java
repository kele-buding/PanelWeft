package org.panelweft.generation.provider;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.panelweft.api.Code;
import org.panelweft.api.CredentialStore;
import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;
import org.panelweft.api.Status;

import static java.util.concurrent.CompletableFuture.completedFuture;

/**
 * Content-free, authenticated model lookup. The catalog verifies model visibility and modalities.
 * The direct-image protocol comes from BailianModels, not a claim of inference entitlement.
 * See https://help.aliyun.com/zh/model-studio/list-models .
 */
public final class BailianModelProbe implements ProviderProbe {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_BYTES = 1_048_576;
    private final CredentialGuard credentials;
    private final Function<HttpRequest, CompletionStage<BailianHttpResponse>> transport;

    public BailianModelProbe(CredentialStore credentials) {
        this(credentials, BailianModelProbe::get);
    }

    BailianModelProbe(CredentialStore credentials,
                      Function<HttpRequest, CompletionStage<BailianHttpResponse>> transport) {
        this.credentials = new CredentialGuard(credentials, new EndpointCapabilityCache());
        this.transport = Objects.requireNonNull(transport);
    }

    @Override public CompletionStage<Result<ProviderCapabilities>> probe(ServiceSetting setting) {
        var endpoint = setting.endpoint();
        if (!setting.enabled() || !BailianImageProvider.supports(endpoint)) {
            return failed(Code.PROVIDER_UNAVAILABLE, "请选择已启用的百炼模型及业务空间");
        }
        String host = URI.create(endpoint.address()).getHost().toLowerCase(java.util.Locale.ROOT);
        if (!host.endsWith(".maas.aliyuncs.com")) {
            return failed(Code.PROVIDER_UNAVAILABLE, "查询模型需要北京或新加坡业务空间域名");
        }
        // Both host and model are allow-listed. No project data or generation parameters are accepted.
        URI uri = URI.create("https://" + host + "/api/v1/models?model=" + endpoint.model()
                + "&capabilities=IG&page_size=1");
        var request = new AtomicReference<HttpRequest>();
        return completedFuture(endpoint).thenCompose(service -> credentials.use(service, key -> {
            if (key != null && key.length > 0) {
                request.compareAndSet(null, HttpRequest.newBuilder(uri).GET().timeout(Duration.ofSeconds(15))
                        .header("Authorization", "Bearer " + new String(key)).build());
            }
        })).thenCompose(grant -> {
            var get = request.getAndSet(null);
            if (grant.status() != Status.OK || get == null) {
                return failed(Code.CREDENTIAL_UNAVAILABLE, "无法取得百炼凭据");
            }
            return transport.apply(get).thenApply(reply -> verify(endpoint.model(), reply));
        }).exceptionally(failure -> ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, "模型清单查询失败，请检查网络和凭据"));
    }

    private static Result<ProviderCapabilities> verify(String model, BailianHttpResponse reply) {
        if (reply.status() == 401 || reply.status() == 403) {
            return ProviderResults.failed(Code.CREDENTIAL_UNAVAILABLE, "模型清单鉴权失败");
        }
        if (reply.status() != 200 || reply.body().length() > MAX_BYTES) {
            return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, "无法取得模型清单");
        }
        try {
            var root = JSON.readTree(reply.body());
            var models = root.path("output").path("models");
            if (root.path("success").isBoolean() && root.path("success").booleanValue()
                    && !root.hasNonNull("code") && models.isArray() && models.size() == 1) {
                var entry = models.get(0);
                var metadata = entry.path("inference_metadata");
                if (model.equals(entry.path("model").textValue()) && contains(entry.path("capabilities"), "IG")
                        && contains(metadata.path("request_modality"), "Text")
                        && contains(metadata.path("response_modality"), "Image")) {
                    return new Result<>(Status.OK, BailianModels.require(model).capabilities(), null);
                }
            }
        } catch (IOException invalid) {
            return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, "模型清单格式无效");
        }
        return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, "未核实所选模型的文生图能力");
    }

    private static boolean contains(JsonNode array, String exact) {
        if (array.isArray()) for (var value : array) if (exact.equals(value.textValue())) return true;
        return false;
    }

    private static CompletionStage<Result<ProviderCapabilities>> failed(Code code, String message) {
        return completedFuture(ProviderResults.failed(code, message));
    }

    private static final class Client {
        private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10)).build();
    }

    private static CompletionStage<BailianHttpResponse> get(HttpRequest request) {
        return Client.HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()).thenCompose(response -> {
            var stream = response.body();
            return CompletableFuture.supplyAsync(() -> {
                try (stream) {
                    var bytes = stream.readNBytes(MAX_BYTES + 1);
                    return new BailianHttpResponse(response.statusCode(), bytes.length > MAX_BYTES
                            ? "" : new String(bytes, StandardCharsets.UTF_8));
                } catch (IOException failure) {
                    throw new java.util.concurrent.CompletionException(failure);
                }
            }).orTimeout(15, TimeUnit.SECONDS).whenComplete((value, failure) -> {
                if (failure != null) {
                    try { stream.close(); } catch (IOException ignored) { /* already failed */ }
                }
            });
        });
    }
}
