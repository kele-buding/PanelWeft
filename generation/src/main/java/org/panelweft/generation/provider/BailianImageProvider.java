package org.panelweft.generation.provider;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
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
        this.mapper = Objects.requireNonNull(mapper, "mapper").copy()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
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
        if (BailianTransport.tracingEnabled()) {
            throw callFailure(false, Code.PROVIDER_UNAVAILABLE, "HTTP_TRACING", "请关闭 HTTP 调试输出后再生成");
        }
        URI uri = endpointUri(request.endpoint());
        String body = buildBody(request, profile);
        return call(uri, request.endpoint(), body, credentials);
    }

    private CompletionStage<ProviderResult> call(URI uri, Endpoint endpoint, String body,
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
                            result.complete(responseResult(http));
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

    /** Wan truncates longer prompts on the service. Qwen's token recommendation is not a character limit. */
    public static void validatePrompt(BailianModelProfile profile, String prompt) {
        if (prompt == null || prompt.isBlank()) {
            throw callFailure(false, Code.INVALID_ARGUMENT, "EMPTY_PROMPT", "请填写生成要求");
        }
        if (profile.maxPromptCharacters() > 0 && prompt.codePointCount(0, prompt.length()) > profile.maxPromptCharacters()) {
            throw callFailure(false, Code.INVALID_ARGUMENT, "PROMPT_TOO_LONG",
                    "万相最多接收 5000 个字符，请精简生成要求或所选输入后重新预览");
        }
    }

    private String buildBody(ProviderRequest request, BailianModelProfile profile) {
        validatePrompt(profile, request.prompt());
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

    private ProviderResult responseResult(BailianHttpResponse response) {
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
            if (root == null || status != 200 || root.path("success").isBoolean()
                    && !root.path("success").booleanValue()) {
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
            if (images.size() != 1 || reportedCount != null && reportedCount != 1) {
                return outcome(AttemptRecord.RemoteOutcome.UNKNOWN, reportedCount,
                        requestId, status, "RESPONSE_SHAPE", "百炼响应图片数量异常，停止自动交付",
                        inputTokens, outputTokens, totalTokens, usageSource, List.of());
            }
            return new ProviderResult(SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                    AttemptRecord.RemoteOutcome.SUCCEEDED, List.of(), requestId, null, status,
                    null, null, inputTokens, outputTokens, totalTokens, reportedCount, null,
                    null, usageSource, images);
        }
        if (status >= 400 && status < 500 && status != 408 && status != 499) {
            return outcome(AttemptRecord.RemoteOutcome.FAILED, reportedCount, requestId,
                    status, errorCode == null || errorCode.isBlank() ? "HTTP_" + status : errorCode,
                    failureMessage(status, errorCode), inputTokens, outputTokens, totalTokens, usageSource,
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

    private static List<RemoteImage> remoteImages(JsonNode root) {
        JsonNode output = root.path("output");
        if (output.has("finished") && !output.get("finished").asBoolean(false)) return List.of();
        JsonNode choices = output.path("choices");
        if (!choices.isArray() || choices.size() != 1) return List.of();
        JsonNode choice = choices.get(0);
        if (choice.hasNonNull("finish_reason") && !"stop".equals(choice.get("finish_reason").textValue())
                || choice.path("finished").isBoolean() && !choice.path("finished").booleanValue()) {
            return List.of();
        }
        JsonNode message = choice.path("message");
        if (message.has("role") && !"assistant".equals(message.get("role").textValue())) return List.of();
        JsonNode content = message.path("content");
        if (!content.isArray() || content.size() != 1) return List.of();
        var item = content.get(0);
        if (item.has("type") && !"image".equals(item.get("type").textValue())) return List.of();
        String url = item.path("image").textValue();
        if (url == null || !BailianImages.trusted(URI.create(url))) {
            throw new IllegalArgumentException("不受信任的图片地址");
        }
        return List.of(new RemoteImage(url, Media.PNG));
    }

    private static String failureMessage(int status, String errorCode) {
        String code = errorCode == null ? "" : errorCode.toLowerCase(Locale.ROOT);
        if (status == 401) return "百炼鉴权失败";
        if (code.equals("arrearage") || code.equals("throttling.allocationquota")
                || code.equals("insufficient_quota") || status == 402) {
            return "服务额度或账户状态受限，请在服务方核对";
        }
        return switch (status) {
            case 403 -> "无权访问所选模型或服务，请核对模型授权及地域";
            case 404 -> "服务或模型不存在，请核对服务地址及模型";
            case 429 -> "百炼请求被限流，未自动重试";
            case 400, 422 -> "百炼拒绝请求，请核对模型、输入内容及尺寸";
            default -> "百炼拒绝请求";
        };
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

    /**
     * Single recipient identity for configuration, probing and inference. Accept the old native
     * prefix or a pasted full inference URL once. Never resolve user-controlled relative paths.
     */
    public static String normalizeBaseUrl(String raw) {
        try {
            URI address = URI.create(raw == null ? "" : raw.strip());
            String host = address.getHost();
            if (!"https".equalsIgnoreCase(address.getScheme()) || host == null || !approvedHost(host)
                    || !address.getRawAuthority().equalsIgnoreCase(host)
                    && !address.getRawAuthority().equalsIgnoreCase(host + ":443")
                    || address.getRawQuery() != null || address.getRawFragment() != null) {
                throw new IllegalArgumentException();
            }
            String path = address.getRawPath();
            int last = path.length();
            while (last > 0 && path.charAt(last - 1) == '/') last--;
            path = path.substring(0, last);
            if (!path.isEmpty() && !path.equals("/api/v1") && !path.equals(ENDPOINT_PATH)) {
                throw new IllegalArgumentException();
            }
            return "https://" + host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException invalid) {
            // URI.create diagnostics can contain the entire input, including a mistakenly pasted key.
            throw new IllegalArgumentException("请填写受支持的百炼 HTTPS 服务根地址，去掉用户名、查询参数和片段");
        }
    }

    static boolean sharedHost(String baseUrl) {
        return APPROVED_SHARED_HOSTS.contains(URI.create(normalizeBaseUrl(baseUrl)).getHost());
    }

    private static URI endpointUri(Endpoint endpoint) {
        try {
            return URI.create(normalizeBaseUrl(endpoint.address()) + ENDPOINT_PATH);
        } catch (IllegalArgumentException invalid) {
            throw callFailure(false, Code.PROVIDER_UNAVAILABLE, "ENDPOINT", "无效或不受支持的百炼服务地址");
        }
    }

    private static boolean approvedHost(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if (APPROVED_SHARED_HOSTS.contains(normalized)) {
            return true;
        }
        String[] labels = normalized.split("\\.", -1);
        return labels.length == 5
                && labels[0].matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
                && !labels[0].startsWith("sk-")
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
