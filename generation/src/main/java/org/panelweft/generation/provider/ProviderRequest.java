package org.panelweft.generation.provider;

import java.util.Objects;
import java.util.UUID;

import org.panelweft.api.Endpoint;
import org.panelweft.api.Parameters;
import org.panelweft.api.TaskId;

/** One approved single-image request. It never contains credentials. */
public record ProviderRequest(UUID intentId, TaskId taskId, int attemptNo, Endpoint endpoint,
                              String prompt, Parameters parameters) {
    public ProviderRequest {
        Objects.requireNonNull(intentId, "intentId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(prompt, "prompt");
        Objects.requireNonNull(parameters, "parameters");
        if (attemptNo <= 0 || prompt.isBlank()) {
            throw new IllegalArgumentException("invalid provider request");
        }
    }

    @Override
    public String toString() {
        return "ProviderRequest[redacted]";
    }
}
