package org.panelweft.generation.provider;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.panelweft.api.Code;
import org.panelweft.api.Endpoint;
import org.panelweft.api.Media;
import org.panelweft.api.Mode;
import org.panelweft.api.Parameters;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.SendIntentRecord;

/**
 * First-release Bailian adapter. It sends one approved text-only synchronous request and returns
 * either the provider's HTTPS image references or a recorded HTTP/protocol failure. Downloading
 * and local landing are intentionally separate from this class.
 */
public final class BailianImageProvider implements ImageProviderAdapter {
    public static final String ENDPOINT_PATH =
            "/api/v1/services/aigc/multimodal-generation/generation";
    private static final Set<String> APPROVED_WORKSPACE_REGIONS =
            Set.of("cn-beijing", "ap-southeast-1");
    private static final Set<String> APPROVED_SHARED_HOSTS =
            Set.of("dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com");

    private final BailianTransport transport;
    private final ObjectMapper mapper;

    public BailianImageProvider(BailianTransport transport) {
        this(transport, new ObjectMapper());
    }

    public BailianImageProvider(BailianTransport transport, ObjectMapper mapper) {
        this.transport = Objects.requireNonNull(transport, "transport");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public Mode mode() {
        return Mode.REAL;
    }

    @Override
    public CompletionStage<ProviderResult> submit(ProviderRequest request,
                                                   CredentialGuard credentials) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(credentials, "credentials");
        BailianModelProfile profile = BailianModels.find(request.endpoint().model())
                .orElseThrow(() -> callFailure(false, Code.PROVIDER_UNAVAILABLE,
                        "UNSUPPORTED_MODEL", "未支持的百炼模型"));
        if (request.endpoint().mode() != Mode.REAL) {
            throw callFailure(false, Code.PROVIDER_UNAVAILABLE, "MOCK_ENDPOINT",
                    "百炼适配器只接受真实端点");
        }
        URI uri = endpointUri(request.endpoint());
        String body = buildBody(request, profile);
        return call(uri, request.endpoint(), body, profile, credentials);
    }

    private CompletionStage<ProviderResult> call(URI uri, Endpoint endpoint, String body,
                                                 BailianModelProfile profile,
                                                 CredentialGuard credentials) {
        CompletableFuture<ProviderResult> result = new CompletableFuture<>();
        // Claim the one-shot grant for either the transport or a terminal credential failure.
        // A late callback after a rejected or failed borrow must never start a request.
        AtomicBoolean claimed = new AtomicBoolean();
        CompletionStage<org.panelweft.api.Result<Unit>> borrowed;
        try {
            borrowed = credentials.use(endpoint, secret -> {
                if (!claimed.compareAndSet(false, true)) {
                    result.completeExceptionally(callFailure(true, Code.PROVIDER_UNAVAILABLE,
                            "CREDENTIAL_REUSE", "凭据借用异常"));
                    return;
                }
                try {
                    CompletionStage<BailianHttpResponse> response = transport.post(uri, secret,
                            body);
                    if (response == null) {
                        result.completeExceptionally(callFailure(true, Code.PROVIDER_UNAVAILABLE,
                                "TRANSPORT", "百炼请求结果不明"));
                        return;
                    }
                    response.whenComplete((http, failure) -> {
                        if (failure != null) {
                            result.completeExceptionally(callFailure(true,
                                    Code.PROVIDER_UNAVAILABLE, "TRANSPORT",
                                    "百炼请求结果不明"));
                            return;
                        }
                        try {
                            result.complete(responseResult(http, profile));
                        } catch (RuntimeException invalid) {
                            result.completeExceptionally(callFailure(true,
                                    Code.PROVIDER_UNAVAILABLE, "RESPONSE",
                                    "百炼响应无法解析"));
                        }
                    });
                } catch (RuntimeException failure) {
                    result.completeExceptionally(callFailure(true, Code.PROVIDER_UNAVAILABLE,
                            "TRANSPORT", "百炼请求结果不明"));
                }
            });
        } catch (RuntimeException failure) {
            if (claimed.compareAndSet(false, true)) {
                result.completeExceptionally(callFailure(false, Code.CREDENTIAL_UNAVAILABLE,
                        "CREDENTIAL", "凭据借用失败"));
            }
            return result;
        }
        borrowed.whenComplete((used, failure) -> {
            if (result.isDone()) {
                return;
            }
            if (failure != null) {
                if (claimed.compareAndSet(false, true)) {
                    result.completeExceptionally(callFailure(false, Code.CREDENTIAL_UNAVAILABLE,
                            "CREDENTIAL", "凭据借用失败"));
                }
                return;
            }
            if (used == null || used.status() != Status.OK) {
                if (claimed.compareAndSet(false, true)) {
                    result.completeExceptionally(callFailure(false, Code.CREDENTIAL_UNAVAILABLE,
                            "CREDENTIAL", "凭据不可用"));
                }
            } else if (claimed.compareAndSet(false, true)) {
                result.completeExceptionally(callFailure(false, Code.CREDENTIAL_UNAVAILABLE,
                        "CREDENTIAL", "凭据未提供"));
            }
            // If the callback already started the request, its HTTP outcome completes the result.
        });
        return result;
    }

    /** Keep preview and transport validation identical. No network or credentials involved. */
    public static void validateOutput(BailianModelProfile profile, Parameters parameters) {
        Integer count = parameters.count();
        if (count != null && count != 1) {
            throw callFailure(false, Code.INVALID_ARGUMENT, "UNSUPPORTED_COUNT",
                    "首版一次只允许请求一张图片");
        }
        String aspect = parameters.aspect();
        if (aspect != null && !aspect.isBlank()) {
            throw callFailure(false, Code.INVALID_ARGUMENT, "UNSUPPORTED_ASPECT",
                    "首版百炼适配不发送未核实的画幅字段");
        }
        Integer width = parameters.width();
        Integer height = parameters.height();
        if (width != null) {
            long pixels = (long) width * height;
            if (pixels < profile.minOutputPixels() || pixels > profile.maxOutputPixels()
                    || !((long) width * 8 >= height && (long) height * 8 >= width)) {
                throw callFailure(false, Code.INVALID_ARGUMENT, "UNSUPPORTED_SIZE",
                        "尺寸不在当前模型已核实的范围内");
            }
        }
    }

    private String buildBody(ProviderRequest request, BailianModelProfile profile) {
        ObjectNode root = mapper.createObjectNode();
        root.put("model", profile.model());
        ObjectNode input = root.putObject("input");
        ArrayNode messages = input.putArray("messages");
        ObjectNode message = messages.addObject();
        message.put("role", "user");
        ArrayNode content = message.putArray("content");
        content.addObject().put("text", request.prompt());

        ObjectNode parameters = root.putObject("parameters");
        validateOutput(profile, request.parameters());
        parameters.put("n", 1);
        if (request.parameters().width() != null) {
            parameters.put("size", request.parameters().width() + "*" + request.parameters().height());
        }
        // The first release keeps the confirmed prompt stable: no hidden enhancement/thinking.
        if (profile.supportsPromptExtend()) {
            parameters.put("prompt_extend", false);
        }
        if (profile.supportsThinkingMode()) {
            parameters.put("thinking_mode", false);
        }
        if (profile.acceptsResponseFormat()) {
            parameters.put("response_format", "url");
        }
        try {
            return mapper.writeValueAsString(root);
        } catch (JsonProcessingException failure) {
            throw callFailure(false, Code.INVALID_ARGUMENT, "REQUEST_ENCODING",
                    "百炼请求无法编码");
        }
    }

    private ProviderResult responseResult(BailianHttpResponse response,
                                          BailianModelProfile profile) {
        int status = response.status();
        JsonNode root = null;
        try {
            if (response.body() != null && !response.body().isBlank()) {
                root = mapper.readTree(response.body());
            }
        } catch (JsonProcessingException ignored) {
            // An unparseable body is diagnostic only; it is never copied into task messages.
        }
        String requestId = text(root, "request_id");
        String errorCode = text(root, "code");
        JsonNode usage = root == null ? null : root.get("usage");
        Integer inputTokens = integer(usage, "input_tokens");
        Integer outputTokens = integer(usage, "output_tokens");
        Integer totalTokens = integer(usage, "total_tokens");
        Integer reportedCount = integer(usage, "image_count");
        if (reportedCount == null) {
            reportedCount = integer(usage, "output_image_count");
        }
        String usageSource = usage == null ? "UNKNOWN" : "BAILIAN";

        if (status >= 200 && status < 300) {
            if (root == null) {
                return outcome(AttemptRecord.RemoteOutcome.UNKNOWN, reportedCount,
                        requestId, status, "INVALID_RESPONSE", "百炼响应无法解析",
                        inputTokens, outputTokens, totalTokens, usageSource, List.of());
            }
            if (errorCode != null && !errorCode.isBlank()) {
                return outcome(AttemptRecord.RemoteOutcome.UNKNOWN, reportedCount,
                        requestId, status, errorCode, "百炼返回错误，结果待核对",
                        inputTokens, outputTokens, totalTokens, usageSource, List.of());
            }
            List<RemoteImage> images;
            try {
                images = remoteImages(root);
            } catch (IllegalArgumentException invalid) {
                return outcome(AttemptRecord.RemoteOutcome.UNKNOWN, reportedCount,
                        requestId, status, "INVALID_RESPONSE", "百炼图片引用不可用",
                        inputTokens, outputTokens, totalTokens, usageSource, List.of());
            }
            if (images.size() != 1) {
                return outcome(AttemptRecord.RemoteOutcome.UNKNOWN, reportedCount,
                        requestId, status, "RESPONSE_SHAPE", "百炼响应图片数量异常，停止自动交付",
                        inputTokens, outputTokens, totalTokens, usageSource, List.of());
            }
            return new ProviderResult(SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                    AttemptRecord.RemoteOutcome.SUCCEEDED, List.of(), requestId, null, status,
                    null, null, inputTokens, outputTokens, totalTokens, reportedCount, null,
                    null, usageSource, images);
        }
        if (status >= 400 && status < 500) {
            return outcome(AttemptRecord.RemoteOutcome.FAILED, reportedCount, requestId,
                    status, errorCode == null || errorCode.isBlank() ? "HTTP_" + status : errorCode,
                    failureMessage(status), inputTokens, outputTokens, totalTokens, usageSource,
                    List.of());
        }
        return outcome(AttemptRecord.RemoteOutcome.UNKNOWN, reportedCount, requestId, status,
                errorCode == null || errorCode.isBlank() ? "HTTP_" + status : errorCode,
                "百炼服务异常，结果待核对", inputTokens, outputTokens, totalTokens, usageSource,
                List.of());
    }

    private static ProviderResult outcome(AttemptRecord.RemoteOutcome remoteOutcome,
                                          Integer reportedCount, String requestId, int status,
                                          String errorCode, String message, Integer inputTokens,
                                          Integer outputTokens, Integer totalTokens,
                                          String usageSource, List<RemoteImage> remoteImages) {
        return new ProviderResult(SendIntentRecord.SendEvidence.PROVIDER_RESPONSE, remoteOutcome,
                List.of(), requestId, null, status, errorCode, message, inputTokens, outputTokens,
                totalTokens, reportedCount, null, null, usageSource, remoteImages);
    }

    private List<RemoteImage> remoteImages(JsonNode root) {
        List<RemoteImage> images = new ArrayList<>();
        JsonNode choices = root.path("output").path("choices");
        if (choices.isArray()) {
            for (JsonNode choice : choices) {
                JsonNode content = choice.path("message").path("content");
                if (!content.isArray()) {
                    continue;
                }
                for (JsonNode item : content) {
                    JsonNode image = item.get("image");
                    if (image != null && image.isTextual() && !image.asText().isBlank()) {
                        images.add(new RemoteImage(image.asText(), Media.PNG));
                    }
                }
            }
        }
        return List.copyOf(images);
    }

    private static String failureMessage(int status) {
        if (status == 401 || status == 403) {
            return "百炼鉴权失败";
        }
        if (status == 429) {
            return "百炼请求被限流，未自动重试";
        }
        return "百炼拒绝请求";
    }

    private static String text(JsonNode root, String field) {
        if (root == null) {
            return null;
        }
        JsonNode value = root.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) return null;
        // Identifiers and error codes are persisted and shown in task details. Never retain free
        // text (e.g. an echoed Authorization header), paths or key-shaped strings here.
        String token = value.asText();
        if (!token.matches("[A-Za-z0-9_.:-]{1,128}") || token.toLowerCase(Locale.ROOT).contains("sk-")) {
            return "code".equals(field) ? "PROVIDER_ERROR" : null;
        }
        return token;
    }

    private static Integer integer(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber()) {
            return null;
        }
        long result = value.asLong();
        return result >= 0 && result <= Integer.MAX_VALUE ? (int) result : null;
    }

    /** Validate a settings selection without building a request or borrowing a credential. */
    public static boolean supports(Endpoint endpoint) {
        if (endpoint == null || endpoint.mode() != Mode.REAL || BailianModels.find(endpoint.model()).isEmpty()) {
            return false;
        }
        try {
            endpointUri(endpoint);
            return true;
        } catch (ProviderCallException rejected) {
            return false;
        }
    }

    private static URI endpointUri(Endpoint endpoint) {
        try {
            URI address = URI.create(endpoint.address());
            if (!"https".equalsIgnoreCase(address.getScheme()) || address.getHost() == null
                    || address.getUserInfo() != null || address.getQuery() != null
                    || address.getFragment() != null
                    || (address.getPort() != -1 && address.getPort() != 443)
                    || !approvedHost(address.getHost())) {
                throw callFailure(false, Code.PROVIDER_UNAVAILABLE, "ENDPOINT",
                        "百炼端点不是已批准的官方业务空间或共享主机");
            }
            String path = address.getPath() == null ? "" : address.getPath();
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            if (path.isEmpty() || path.equals("/api/v1")) {
                path = ENDPOINT_PATH;
            }
            if (!path.equals(ENDPOINT_PATH)) {
                throw callFailure(false, Code.PROVIDER_UNAVAILABLE, "ENDPOINT",
                        "百炼端点路径不符合已核实的同步图像接口");
            }
            return new URI("https", null, address.getHost().toLowerCase(Locale.ROOT), -1,
                    path, null, null);
        } catch (ProviderCallException failure) {
            throw failure;
        } catch (java.net.URISyntaxException failure) {
            throw callFailure(false, Code.PROVIDER_UNAVAILABLE, "ENDPOINT",
                    "百炼端点地址无效");
        } catch (RuntimeException failure) {
            throw callFailure(false, Code.PROVIDER_UNAVAILABLE, "ENDPOINT",
                    "百炼端点地址无效");
        }
    }

    private static boolean approvedHost(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if (APPROVED_SHARED_HOSTS.contains(normalized)) {
            return true;
        }
        String[] labels = normalized.split("\\.", -1);
        return labels.length == 5
                && labels[0].matches("[a-z0-9][a-z0-9_-]*")
                && APPROVED_WORKSPACE_REGIONS.contains(labels[1])
                && labels[2].equals("maas")
                && labels[3].equals("aliyuncs")
                && labels[4].equals("com");
    }

    private static ProviderCallException callFailure(boolean maybeAccepted, Code code,
                                                     String errorCode, String message) {
        return new ProviderCallException(maybeAccepted, code, null, errorCode, message);
    }
}
