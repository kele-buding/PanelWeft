package org.panelweft.generation.provider;

import java.time.Clock;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Status;

import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;

/**
 * Performs only a safe capability probe. Implementations must not send story text, selected
 * character/scene text, image bytes or project paths.
 */
public interface ProviderProbe {
    CompletionStage<Result<ProviderCapabilities>> probe(ServiceSetting setting);

    /** An adapter may explicitly report a documented protocol without a remote model catalog. */
    default CompletionStage<Result<ProbeView>> report(ServiceSetting setting, Clock clock) {
        return probe(setting).thenApply(reply -> reply.status() == Status.OK
                ? new Result<>(Status.OK, new ProbeView(setting, clock.instant(), reply.value()), null)
                : new Result<>(reply.status(), null, reply.problem()));
    }
}
