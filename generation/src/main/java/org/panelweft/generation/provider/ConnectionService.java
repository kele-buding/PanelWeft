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
        if (setting.endpoint().mode() == Mode.MOCK) {
            ProbeView view = new ProbeView(setting, clock.instant(), ProviderCapabilities.mock());
            capabilities.put(view);
            return CompletableFuture.completedFuture(
                    new Result<>(Status.OK, view, null));
        }
        if (!setting.enabled()) {
            return CompletableFuture.completedFuture(
                    ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, "服务未启用"));
        }
        return credentials.requirePresent(setting.endpoint())
                .thenCompose(credential -> {
                    if (credential.status() != Status.OK) {
                        return CompletableFuture.completedFuture(
                                ProviderResults.<ProbeView>failed(Code.CREDENTIAL_UNAVAILABLE,
                                        "未设置可用凭据，无法测试连接"));
                    }
                    return probe.probe(setting).thenApply(result -> {
                        if (result.status() != Status.OK) {
                            return new Result<ProbeView>(result.status(), null, result.problem());
                        }
                        ProbeView view = new ProbeView(setting, clock.instant(), result.value());
                        capabilities.put(view);
                        return new Result<>(Status.OK, view, null);
                    });
                })
                .exceptionally(failure -> ProviderResults.failed(Code.PROVIDER_UNAVAILABLE,
                        "连接测试失败或结果不可确认"));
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
            return CompletableFuture.completedFuture(
                    new Result<>(Status.OK, found.get(), null));
        });
    }
}
