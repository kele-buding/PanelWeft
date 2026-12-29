package org.panelweft.generation.provider;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import org.panelweft.api.Code;
import org.panelweft.api.CredentialState;
import org.panelweft.api.CredentialStore;
import org.panelweft.api.Endpoint;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;

/**
 * Secret boundary for B. It never retains a secret, never logs one and always wipes the borrowed
 * array after a use callback. A successful set/remove invalidates all capability evidence for the
 * endpoint. Callers must check {@link #requirePresent(Endpoint)} before dispatch.
 */
public final class CredentialGuard {
    private final CredentialStore store;
    private final EndpointCapabilityCache capabilities;

    public CredentialGuard(CredentialStore store, EndpointCapabilityCache capabilities) {
        this.store = Objects.requireNonNull(store, "store");
        this.capabilities = Objects.requireNonNull(capabilities, "capabilities");
    }

    public CompletionStage<Result<CredentialState>> status(Endpoint endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        return store.status(endpoint);
    }

    public CompletionStage<Result<Unit>> requirePresent(Endpoint endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        return status(endpoint).handle((result, failure) -> {
            if (failure != null || result == null || result.status() != Status.OK) {
                return ProviderResults.<Unit>failed(
                        Code.CREDENTIAL_UNAVAILABLE, "凭据状态不可读取");
            }
            if (result.value() != CredentialState.PRESENT) {
                return ProviderResults.<Unit>failed(
                        Code.CREDENTIAL_UNAVAILABLE, "未设置可用凭据");
            }
            return new Result<Unit>(Status.OK, Unit.DONE, null);
        });
    }

    /**
     * The caller keeps ownership of its array; this method passes a transient copy to the store
     * and clears that copy after the store operation finishes.
     */
    public CompletionStage<Result<Unit>> set(Endpoint endpoint, char[] secret) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(secret, "secret");
        char[] copy = secret.clone();
        return store.set(endpoint, copy)
                .whenComplete((result, failure) -> Arrays.fill(copy, '\0'))
                .thenApply(result -> {
                    if (result.status() == Status.OK) {
                        capabilities.invalidate(endpoint);
                    }
                    return result;
                });
    }

    public CompletionStage<Result<Unit>> remove(Endpoint endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        return store.remove(endpoint).thenApply(result -> {
            if (result.status() == Status.OK) {
                capabilities.invalidate(endpoint);
            }
            return result;
        });
    }

    /**
     * Borrow for constructing a single authorized request. The callback must be short, must not
     * wait on network or persist the array, and is invoked only for the real transport boundary.
     * The array is wiped in all outcomes.
     */
    public CompletionStage<Result<Unit>> use(Endpoint endpoint, Consumer<char[]> binder) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(binder, "binder");
        return store.use(endpoint, secret -> {
            try {
                binder.accept(secret);
            } finally {
                if (secret != null) {
                    Arrays.fill(secret, '\0');
                }
            }
        });
    }
}
