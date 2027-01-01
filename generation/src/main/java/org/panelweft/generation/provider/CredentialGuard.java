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
    private final Runnable invalidatePreviews;
    private final ProbeView proof;

    public CredentialGuard(CredentialStore store, EndpointCapabilityCache capabilities) {
        this(store, capabilities, () -> {});
    }

    public CredentialGuard(CredentialStore store, EndpointCapabilityCache capabilities,
                           Runnable invalidatePreviews) {
        this(store, capabilities, invalidatePreviews, null);
    }

    private CredentialGuard(CredentialStore store, EndpointCapabilityCache capabilities,
                            Runnable invalidatePreviews, ProbeView proof) {
        this.proof = proof;
        this.invalidatePreviews = Objects.requireNonNull(invalidatePreviews);
        this.store = Objects.requireNonNull(store, "store");
        this.capabilities = Objects.requireNonNull(capabilities, "capabilities");
    }

    /** Bind one transport callback to the exact probe observed at preflight. */
    public CredentialGuard boundTo(ProbeView proof) {
        return new CredentialGuard(store, capabilities, invalidatePreviews, Objects.requireNonNull(proof));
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
        invalidate(endpoint);
        char[] copy = secret.clone();
        try {
            return store.set(endpoint, copy)
                    .whenComplete((result, failure) -> {
                        Arrays.fill(copy, '\0');
                        // A lost response may have changed the credential as well.
                        invalidate(endpoint);
                    }).toCompletableFuture().minimalCompletionStage();
        } catch (RuntimeException failure) {
            Arrays.fill(copy, '\0');
            invalidate(endpoint);
            throw failure;
        }
    }

    public CompletionStage<Result<Unit>> remove(Endpoint endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        invalidate(endpoint);
        try {
            return store.remove(endpoint).whenComplete((result, failure) -> invalidate(endpoint))
                    .toCompletableFuture().minimalCompletionStage();
        } catch (RuntimeException failure) {
            invalidate(endpoint);
            throw failure;
        }
    }

    private void invalidate(Endpoint endpoint) {
        capabilities.invalidate(endpoint);
        invalidatePreviews.run();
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
                // A credential callback can arrive long after the settings were replaced.
                if (proof == null || (proof.setting().endpoint().equals(endpoint)
                        && capabilities.find(proof.setting()).orElse(null) == proof)) binder.accept(secret);
            } finally {
                if (secret != null) {
                    Arrays.fill(secret, '\0');
                }
            }
        });
    }
}
