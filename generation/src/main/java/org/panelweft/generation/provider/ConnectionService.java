package org.panelweft.generation.provider;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.Code;
import org.panelweft.api.Mode;
import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;
import org.panelweft.api.Status;
import org.panelweft.api.Support;

/**
 * Connects safe capability checks, credential state and the capability cache. It never sends
 * creative content and never mutates service settings. A real service requires both current
 * credentials and a verified direct-single-image capability before dispatch can be allowed.
 */
public final class ConnectionService {
    private final EndpointCapabilityCache capabilities;
    private final CredentialGuard credentials;
    private final ProviderProbe probe;
    private final Clock clock;

    public ConnectionService(EndpointCapabilityCache capabilities, CredentialGuard credentials,
                             ProviderProbe probe, Clock clock) {
        this.capabilities = Objects.requireNonNull(capabilities, "capabilities");
        this.credentials = Objects.requireNonNull(credentials, "credentials");
        this.probe = Objects.requireNonNull(probe, "probe");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Optional<ProbeView> cached(ServiceSetting setting) {
        return capabilities.find(setting);
    }

    /** Safe connection test. No provider generation request is issued by this method. */
    public CompletionStage<Result<ProbeView>> probe(ServiceSetting setting) {
        Objects.requireNonNull(setting, "setting");
        EndpointCapabilityCache.ProbeAttempt attempt =
                capabilities.beginProbe(setting.endpoint());
        if (setting.endpoint().mode() == Mode.MOCK) {
            ProbeView view = new ProbeView(setting, clock.instant(), ProviderCapabilities.mock());
            if (!capabilities.publish(attempt, view)) {
                return CompletableFuture.completedFuture(
                        ProviderResults.failed(Code.PROVIDER_UNAVAILABLE,
                                "连接测试已被更新探测取代"));
            }
            return CompletableFuture.completedFuture(
                    new Result<>(Status.OK, view, null));
        }
        if (!setting.enabled()) {
            capabilities.failProbe(attempt);
            return CompletableFuture.completedFuture(
                    ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, "服务未启用"));
        }
        CompletionStage<Result<ProbeView>> probing;
        try {
            probing = credentials.requirePresent(setting.endpoint())
                    .thenCompose(credential -> {
                        if (credential.status() != Status.OK) {
                            capabilities.failProbe(attempt);
                            return CompletableFuture.completedFuture(
                                    ProviderResults.<ProbeView>failed(
                                            Code.CREDENTIAL_UNAVAILABLE,
                                            "未设置可用凭据，无法测试连接"));
                        }
                        CompletionStage<Result<ProviderCapabilities>> call;
                        try {
                            call = probe.probe(setting);
                        } catch (RuntimeException failure) {
                            call = CompletableFuture.failedFuture(failure);
                        }
                        if (call == null) {
                            capabilities.failProbe(attempt);
                            return CompletableFuture.completedFuture(
                                    ProviderResults.<ProbeView>failed(
                                            Code.PROVIDER_UNAVAILABLE,
                                            "连接测试失败或结果不可确认"));
                        }
                        return call.handle((result, failure) -> {
                            if (failure != null || result == null) {
                                capabilities.failProbe(attempt);
                                return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE,
                                        "连接测试失败或结果不可确认");
                            }
                            if (result.status() != Status.OK) {
                                capabilities.failProbe(attempt);
                                return new Result<ProbeView>(result.status(), null,
                                        result.problem());
                            }
                            ProbeView view = new ProbeView(setting, clock.instant(),
                                    result.value());
                            if (!capabilities.publish(attempt, view)) {
                                return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE,
                                        "连接测试已被更新探测取代");
                            }
                            return new Result<>(Status.OK, view, null);
                        });
                    });
        } catch (RuntimeException failure) {
            capabilities.failProbe(attempt);
            probing = CompletableFuture.failedFuture(failure);
        }
        return probing.exceptionally(failure -> {
            capabilities.failProbe(attempt);
            return ProviderResults.failed(Code.PROVIDER_UNAVAILABLE,
                    "连接测试失败或结果不可确认");
        });
    }

    /**
     * Pre-dispatch gate. It requires the exact tested revision, a verified text-to-image and
     * single-image direct capability, and a readable present credential. A missing or stale
     * result is never treated as supported.
     */
    public CompletionStage<Result<ProbeView>> readyForDispatch(ServiceSetting setting) {
        Objects.requireNonNull(setting, "setting");
        if (setting.endpoint().mode() == Mode.MOCK) {
            ProbeView mock = new ProbeView(setting, clock.instant(), ProviderCapabilities.mock());
            return CompletableFuture.completedFuture(
                    new Result<>(Status.OK, mock, null));
        }
        if (!setting.enabled()) {
            return CompletableFuture.completedFuture(
                    ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, "服务未启用"));
        }
        Optional<ProbeView> found = capabilities.find(setting);
        if (found.isEmpty()) {
            return CompletableFuture.completedFuture(
                    ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, "当前配置尚未完成能力核验"));
        }
        ProviderCapabilities known = found.get().capabilities();
        if (known.textToImage() != Support.YES || known.singleImageDirect() != Support.YES) {
            return CompletableFuture.completedFuture(
                    ProviderResults.failed(Code.PROVIDER_UNAVAILABLE,
                            "单图直返必要能力尚未核实"));
        }
        return credentials.requirePresent(setting.endpoint()).thenCompose(credential -> {
            if (credential.status() != Status.OK) {
                return CompletableFuture.completedFuture(
                        ProviderResults.<ProbeView>failed(Code.CREDENTIAL_UNAVAILABLE,
                                "未设置可用凭据"));
            }
            Optional<ProbeView> rechecked = capabilities.find(setting);
            if (rechecked.isEmpty()) {
                return CompletableFuture.completedFuture(
                        ProviderResults.<ProbeView>failed(Code.PROVIDER_UNAVAILABLE,
                                "能力核验已失效，请重新测试连接"));
            }
            ProviderCapabilities current = rechecked.get().capabilities();
            if (current.textToImage() != Support.YES
                    || current.singleImageDirect() != Support.YES) {
                return CompletableFuture.completedFuture(
                        ProviderResults.<ProbeView>failed(Code.PROVIDER_UNAVAILABLE,
                                "单图直返必要能力尚未核实"));
            }
            return CompletableFuture.completedFuture(new Result<>(Status.OK,
                    rechecked.get(), null));
        });
    }
}
