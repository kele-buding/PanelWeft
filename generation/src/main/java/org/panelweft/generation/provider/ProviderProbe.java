package org.panelweft.generation.provider;

import java.util.concurrent.CompletionStage;

import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;

/**
 * Performs only a safe capability probe. Implementations must not send story text, selected
 * character/scene text, image bytes or project paths. No implementation is registered for a real
 * service until the service, model, endpoint and authorization are approved.
 */
public interface ProviderProbe {
    CompletionStage<Result<ProviderCapabilities>> probe(ServiceSetting setting);
}
