package org.panelweft.generation.provider;

import java.util.concurrent.CompletionStage;

import org.panelweft.api.Mode;

/**
 * One direct-single-image provider. A real implementation may borrow credentials only through
 * the supplied guard, and only to construct its request. A mock implementation ignores the guard
 * and performs no network or credential access.
 */
public interface ImageProviderAdapter {
    Mode mode();

    CompletionStage<ProviderResult> submit(ProviderRequest request, CredentialGuard credentials);
}
