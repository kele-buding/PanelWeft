package org.panelweft.generation.workspace;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.provider.*;

import static java.util.concurrent.CompletableFuture.completedFuture;

/** PI-22. Only the host persists settings and owns credentials. Never propagate platform diagnostic text. */
final class ServiceConfiguration {
    static final String DEFAULT_ADDRESS = "https://dashscope.aliyuncs.com";
    static final String ADDRESS_HELP = "请填写受支持的百炼 HTTPS 服务根地址，去掉用户名、查询参数和片段";
    private static final String STALE = "服务配置已变化或无法核实，请重新读取";
    private static final String KEY_UNKNOWN = "凭据变更结果待核对，请重新读取并重新设置凭据";
    private final PlatformService platform;
    private final CredentialGuard credentials;
    private final ConnectionService connections;
    private final Consumer<Endpoint> invalidate;
    private volatile boolean uncertain;
    private long probeOrder;

    record Binding(ServiceSetting setting, CredentialState credential, Parameters parameters, String warning) {}

    Parameters defaults(ServiceSetting setting) {
        return platform instanceof ServicePreferences prefs ? prefs.defaults(setting) : ServicePreferences.DEFAULTS;
    }

    private String warning() {
        return platform instanceof ServicePreferences prefs ? prefs.settingsWarning() : "";
    }

    ServiceConfiguration(PlatformService platform, CredentialGuard credentials, ConnectionService connections,
                         Consumer<Endpoint> invalidate) {
        this.platform = platform;
        this.credentials = credentials;
        this.connections = connections;
        this.invalidate = invalidate;
    }

    boolean uncertain() { return uncertain; }

    private static boolean allowed(Endpoint endpoint) {
        return endpoint != null && !LocalGeneration.MOCK.endpoint().id().equals(endpoint.id())
                && BailianImageProvider.supports(endpoint);
    }

    Result<ServiceSetting> draft(ServiceSetting saved, String address, String model, boolean enabled) {
        if (BailianModels.find(model).isEmpty()) return failed("请选择列表中的百炼模型");
        if (address == null || address.isBlank()) return failed(ADDRESS_HELP);
        if (saved != null && !allowed(saved.endpoint())) return failed(STALE);
        String normalized;
        try { normalized = BailianImageProvider.normalizeBaseUrl(address); }
        catch (IllegalArgumentException invalid) { return failed(ADDRESS_HELP); }
        var endpoint = new Endpoint(saved == null ? UUID.randomUUID() : saved.endpoint().id(), Mode.REAL, normalized, model);
        if (!allowed(endpoint)) return failed(ADDRESS_HELP);
        return ok(new ServiceSetting(endpoint, enabled, saved == null ? 0 : saved.revision()));
    }

    private CompletionStage<Result<Optional<ServiceSetting>>> real() {
        return call(platform::settings, "无法读取生成服务配置").thenApply(reply -> {
            if (reply.status() != Status.OK) return failed(STALE);
            var entries = reply.value().stream().filter(s -> s.endpoint().mode() == Mode.REAL).toList();
            if (entries.size() > 1) return failed("检测到多个真实端点，请由工作台核对服务配置");
            if (!entries.isEmpty() && (!allowed(entries.getFirst().endpoint()) || entries.getFirst().revision() < 1))
                return failed("未能核实已保存的端点或模型，请由工作台核对服务配置");
            return ok(entries.stream().findFirst());
        });
    }

    private CompletionStage<Boolean> current(ServiceSetting expected) {
        return real().thenApply(r -> r.status() == Status.OK && Objects.equals(expected, r.value().orElse(null)));
    }

    /** Only called after the user selects real service. Opening the mock pane never touches credentials. */
    CompletionStage<Result<Binding>> load() {
        return real().thenCompose(result -> {
            if (result.status() != Status.OK) return completedFuture(failed(result.problem().message()));
            var saved = result.value().orElse(null);
            if (saved != null) return status(saved);
            if (!(platform instanceof ServicePreferences))
                return completedFuture(ok(new Binding(null, CredentialState.ABSENT, defaults(null), warning())));
            return call(platform::capabilities, KEY_UNKNOWN).thenApply(capabilities -> {
                var state = capabilities.status() == Status.OK && capabilities.value().credentialAvailable()
                        ? CredentialState.ABSENT : CredentialState.UNREADABLE;
                return ok(new Binding(null, state, defaults(null), warning()));
            });
        });
    }

    private CompletionStage<Result<Binding>> status(ServiceSetting saved) {
        return call(() -> credentials.status(saved.endpoint()), KEY_UNKNOWN).thenCompose(reply -> {
            var state = reply.status() == Status.OK ? reply.value() : CredentialState.UNREADABLE;
            if (state != CredentialState.PRESENT) invalidate.accept(saved.endpoint());
            return current(saved).thenApply(matches -> matches
                    ? ok(new Binding(saved, state, defaults(saved), warning())) : failed(STALE));
        });
    }

    CompletionStage<Result<Binding>> save(ServiceSetting previous, ServiceSetting requested) {
        return save(previous, requested, defaults(previous));
    }

    CompletionStage<Result<Binding>> save(ServiceSetting previous, ServiceSetting requested, Parameters parameters) {
        if (!allowed(requested.endpoint()) || (previous == null ? requested.revision() != 0
                : !requested.endpoint().id().equals(previous.endpoint().id())
                || previous.revision() != requested.revision())) return completedFuture(failed(STALE));
        if (parameters == null) return completedFuture(failed("请检查默认生成参数"));
        try {
            BailianImageProvider.validateOutput(BailianModels.require(requested.endpoint().model()), parameters);
        } catch (ProviderCallException invalid) {
            return completedFuture(failed(invalid.getMessage()));
        }
        if (previous != null) invalidate.accept(previous.endpoint());
        invalidate.accept(requested.endpoint());
        return current(previous).thenCompose(matches -> {
            if (!matches) return completedFuture(ServiceConfiguration.<Binding>failed(STALE));
            if (requested.equals(previous) && defaults(previous).equals(parameters) && warning().isEmpty())
                return status(previous);
            return configure(requested, parameters).thenCompose(result -> result.status() == Status.OK
                    ? status(result.value()) : completedFuture(failed(result.problem().message())));
        }).whenComplete((result, error) -> {
            if (previous != null) invalidate.accept(previous.endpoint());
            invalidate.accept(requested.endpoint());
        });
    }

    /** CAS on the original revision. Verify both the returned and the persisted endpoint. */
    private CompletionStage<Result<ServiceSetting>> configure(ServiceSetting requested, Parameters parameters) {
        return call(() -> platform instanceof ServicePreferences prefs
                ? prefs.configure(requested, parameters) : platform.configure(requested), STALE).thenCompose(reply -> {
            if (reply.status() != Status.OK || !advanced(requested, reply.value())) {
                return completedFuture(failed(STALE));
            }
            return current(reply.value()).thenApply(matches -> matches ? ok(reply.value()) : failed(STALE));
        });
    }

    private static boolean advanced(ServiceSetting before, ServiceSetting after) {
        return after != null && after.revision() == before.revision() + 1
                && before.endpoint().equals(after.endpoint()) && before.enabled() == after.enabled();
    }

    /** Takes ownership immediately, even when local validation fails or the consumer abandons its wait. */
    CompletionStage<Result<Binding>> set(ServiceSetting saved, char[] chars) {
        try {
            if (chars.length == 0 || chars.length > 1280) return completedFuture(failed("请检查 API Key 长度"));
            for (char c : chars) {
                if (c < 33 || c > 126)
                    return completedFuture(failed("API Key 只能包含非空白的可打印 ASCII 字符"));
            }
            return change(saved, chars.clone());
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    CompletionStage<Result<Binding>> remove(ServiceSetting saved) { return change(saved, null); }

    private CompletionStage<Result<Binding>> change(ServiceSetting saved, char[] secret) {
        var expected = secret == null ? CredentialState.ABSENT : CredentialState.PRESENT;
        return completedFuture(saved).thenCompose(setting -> {
            if (setting == null || !allowed(setting.endpoint())) return completedFuture(false);
            return current(setting);
        }).thenCompose(matches -> {
            if (!matches) return completedFuture(ServiceConfiguration.<Binding>failed(STALE));
            var endpoint = saved.endpoint();
            uncertain = true;
            invalidate.accept(endpoint);
            return call(() -> {
                if (secret == null) return credentials.remove(saved);
                try {
                    return credentials.set(saved, secret);
                } finally {
                    Arrays.fill(secret, '\0');
                }
            }, KEY_UNKNOWN).thenCompose(changed -> {
                if (changed.status() != Status.OK) return checkUnconfirmed(saved);
                return verifyChange(saved, expected);
            });
        }).whenComplete((binding, failure) -> {
            if (secret != null) Arrays.fill(secret, '\0');
            if (saved != null && allowed(saved.endpoint())) invalidate.accept(saved.endpoint());
        }).toCompletableFuture().minimalCompletionStage();
    }

    /** Presence is not proof that a replacement succeeded. Never replay an ambiguous write. */
    private CompletionStage<Result<Binding>> checkUnconfirmed(ServiceSetting saved) {
        return real().thenCompose(read -> {
            var after = read.status() == Status.OK ? read.value().orElse(null) : null;
            if (!warning().isEmpty()) return completedFuture(failed(warning()));
            if (after == null || !after.endpoint().equals(saved.endpoint())) return completedFuture(failed(KEY_UNKNOWN));
            return status(after).thenApply(binding -> failed(binding.status() != Status.OK ? KEY_UNKNOWN
                    : switch (binding.value().credential()) {
                case PRESENT -> "检测到凭据，但无法核实是否已更换。请重新读取并重新设置凭据";
                case ABSENT -> "未检测到凭据，变更结果待核对。请重新读取并重新设置凭据";
                case UNREADABLE -> KEY_UNKNOWN;
            }));
        });
    }

    private CompletionStage<Result<Binding>> verifyChange(ServiceSetting saved, CredentialState expected) {
        return real().thenCompose(read -> {
            var after = read.status() == Status.OK ? read.value().orElse(null) : null;
            // An integrated credential store advances the revision itself. A split host must CAS before reuse.
            if (saved.equals(after)) return configure(saved, defaults(saved));
            return completedFuture(advanced(saved, after) ? ok(after) : ServiceConfiguration.<ServiceSetting>failed(KEY_UNKNOWN));
        }).thenCompose(next -> {
            if (next.status() != Status.OK) return completedFuture(failed(KEY_UNKNOWN));
            return status(next.value()).thenApply(binding -> {
                if (binding.status() != Status.OK || binding.value().credential() != expected) return failed(KEY_UNKNOWN);
                uncertain = false;
                return binding;
            });
        });
    }

    /** Take a ticket before the platform read, which may finish after another full probe. */
    private synchronized long beginProbe(Endpoint endpoint) {
        invalidate.accept(endpoint);
        return ++probeOrder;
    }

    CompletionStage<Result<ProbeView>> probe(ServiceSetting saved) {
        if (LocalGeneration.MOCK.equals(saved)) return connections.probe(saved);
        if (saved == null || !allowed(saved.endpoint()) || !saved.enabled()) return completedFuture(failed(STALE));
        if (uncertain) return completedFuture(failed(KEY_UNKNOWN));
        long ticket = beginProbe(saved.endpoint());
        return current(saved).thenCompose(matches -> {
            CompletionStage<Result<ProbeView>> request;
            synchronized (this) {
                if (!matches || ticket != probeOrder || uncertain)
                    return completedFuture(ServiceConfiguration.<ProbeView>failed(STALE));
                request = connections.probe(saved);
            }
            return request.handle((reply, failure) -> {
                if (failure == null && reply != null && (reply.status() == Status.OK
                        || BailianModelProbe.knownMessage(reply.problem().message()))) return reply;
                return ServiceConfiguration.<ProbeView>failed("连接测试失败，请检查端点、凭据及网络");
            }).thenCompose(probe -> current(saved).thenCompose(stillCurrent -> {
                if (!stillCurrent) return completedFuture(ServiceConfiguration.<ProbeView>failed(STALE));
                if (probe.status() != Status.OK) return completedFuture(probe);
                return call(() -> connections.readyForDispatch(saved), "尚未核实单图文生图能力，请检查模型或授权");
            }).handle((result, error) -> {
                synchronized (this) {
                    if (ticket != probeOrder) return ServiceConfiguration.<ProbeView>failed(STALE);
                    if ((error != null || result.status() != Status.OK) && probe.status() == Status.OK
                            && connections.cached(saved).orElse(null) == probe.value()) invalidate.accept(saved.endpoint());
                    return error == null ? result : ServiceConfiguration.<ProbeView>failed(STALE);
                }
            }));
        });
    }

    private static <T> CompletionStage<Result<T>> call(Supplier<CompletionStage<Result<T>>> action, String fallback) {
        return CompletableFuture.completedFuture(0).thenComposeAsync(ignored -> action.get())
                .handle((reply, error) -> error == null && reply != null && reply.status() == Status.OK
                        ? reply : failed(fallback));
    }

    private static <T> Result<T> ok(T value) { return new Result<>(Status.OK, value, null); }
    private static <T> Result<T> failed(String message) {
        return new Result<>(Status.FAILED, null, new Problem(Code.STATE_CONFLICT, message, null,
                UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }
}
